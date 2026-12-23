package com.albertoventurini.rosiesbooks.provider.googlebooks;

import com.albertoventurini.rosiesbooks.provider.api.EditionQuery;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearchResult;
import com.albertoventurini.rosiesbooks.provider.api.Isbn10;
import com.albertoventurini.rosiesbooks.provider.api.Isbn13;
import com.albertoventurini.rosiesbooks.provider.api.IsbnLookupResult;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.jboss.logging.Logger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Title and author search over Google Books.
 *
 * <p>Google pads its results with editions that lack some of the words and has no option to exclude
 * them, so a fixed number of result batches is read concurrently and filtered here.
 */
@ApplicationScoped
public class GoogleBooksEditionSearch {
  private static final Logger LOG = Logger.getLogger(GoogleBooksEditionSearch.class);

  /** Google returns at most this many volumes for one request, even when asked for more. */
  private static final int BATCH_SIZE = 20;

  private static final Pattern VOLUME_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

  private final HttpClient client;
  private final ObjectMapper json;
  private final URI baseUrl;
  private final Duration requestTimeout;
  private final String apiKey;
  private final int requestCount;

  @Inject
  GoogleBooksEditionSearch(GoogleBooksConfig config, ObjectMapper json) {
    this(
        HttpClient.newBuilder().connectTimeout(config.connectTimeout()).build(),
        json,
        config.baseUrl(),
        config.requestTimeout(),
        config.apiKey(),
        config.searchRequestCount());
  }

  GoogleBooksEditionSearch(
      HttpClient client,
      ObjectMapper json,
      URI baseUrl,
      Duration requestTimeout,
      String apiKey,
      int requestCount) {
    if (requestCount < 1 || requestCount > 10)
      throw new IllegalArgumentException("Google Books search request count must be 1 to 10");
    this.client = client;
    this.json = json;
    this.baseUrl = baseUrl.toString().endsWith("/") ? baseUrl : URI.create(baseUrl + "/");
    this.requestTimeout = requestTimeout;
    this.apiKey = apiKey;
    this.requestCount = requestCount;
  }

  public EditionSearchResult search(EditionQuery query) {
    List<CompletableFuture<Batch>> requests =
        IntStream.range(0, requestCount)
            .mapToObj(index -> batch(query, index * BATCH_SIZE))
            .toList();
    List<Batch> batches = requests.stream().map(CompletableFuture::join).toList();
    if (batches.stream().allMatch(batch -> batch.outcome() == Outcome.RATE_LIMITED))
      return new EditionSearchResult.RateLimited();

    Map<String, SelectedEdition> matches = new LinkedHashMap<>();
    for (Batch batch : batches)
      for (SelectedEdition edition : batch.editions())
        if (query.matches(edition)) matches.putIfAbsent(edition.providerEditionId(), edition);
    boolean partial = batches.stream().anyMatch(batch -> batch.outcome() != Outcome.READ);
    // Without any match, an unread batch means "unknown" rather than "no such book".
    if (partial && matches.isEmpty()) return new EditionSearchResult.Unavailable();
    return new EditionSearchResult.Found(List.copyOf(matches.values()), partial);
  }

  public IsbnLookupResult find(String volumeId) {
    if (volumeId == null || !VOLUME_ID.matcher(volumeId).matches())
      return new IsbnLookupResult.NotFound();
    return send("volumes/" + volumeId + "?key=" + encoded(apiKey))
        .thenApply(response -> volume(volumeId, response))
        .exceptionally(failure -> {
          logFailure(failure);
          return new IsbnLookupResult.Unavailable();
        })
        .join();
  }

  private IsbnLookupResult volume(String volumeId, HttpResponse<String> response) {
    return switch (response.statusCode()) {
      case 200 ->
          GoogleBooksResponses.edition(json.readTree(response.body()))
              .filter(edition -> edition.providerEditionId().equals(volumeId))
              .map(GoogleBooksEditionSearch::withConsistentIsbns)
              .<IsbnLookupResult>map(IsbnLookupResult.Found::new)
              .orElseGet(IsbnLookupResult.MalformedResponse::new);
      case 404 -> new IsbnLookupResult.NotFound();
      case 429 -> new IsbnLookupResult.RateLimited(GoogleBooksResponses.retryAfter(response));
      default -> new IsbnLookupResult.Unavailable();
    };
  }

  private CompletableFuture<Batch> batch(EditionQuery query, int startIndex) {
    return send("volumes?q="
            + encoded(query.text())
            + "&printType=books&maxResults="
            + BATCH_SIZE
            + "&startIndex="
            + startIndex
            + "&key="
            + encoded(apiKey))
        .thenApply(this::batch)
        .exceptionally(failure -> {
          logFailure(failure);
          return Batch.unread(Outcome.UNAVAILABLE);
        });
  }

  private Batch batch(HttpResponse<String> response) {
    if (response.statusCode() == 429) return Batch.unread(Outcome.RATE_LIMITED);
    if (response.statusCode() != 200) return Batch.unread(Outcome.UNAVAILABLE);
    List<SelectedEdition> editions = new ArrayList<>();
    for (JsonNode volume : json.readTree(response.body()).path("items"))
      GoogleBooksResponses.edition(volume)
          .map(GoogleBooksEditionSearch::withConsistentIsbns)
          .ifPresent(editions::add);
    return new Batch(Outcome.READ, editions);
  }

  private CompletableFuture<HttpResponse<String>> send(String path) {
    HttpRequest request =
        HttpRequest.newBuilder(baseUrl.resolve(path)).timeout(requestTimeout).GET().build();
    return client
        .sendAsync(request, HttpResponse.BodyHandlers.ofString())
        .thenCompose(response ->
            response.statusCode() >= 500
                ? client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                : CompletableFuture.completedFuture(response));
  }

  /** Derives a missing ISBN-13 and drops an ISBN-10 that names another edition. */
  private static SelectedEdition withConsistentIsbns(SelectedEdition edition) {
    Optional<Isbn13> derived = edition.isbn10().map(Isbn10::toIsbn13);
    Optional<Isbn13> isbn13 = edition.isbn13().or(() -> derived);
    return new SelectedEdition(
        edition.providerName(),
        edition.providerEditionId(),
        edition.title(),
        edition.subtitle(),
        edition.authors(),
        edition.format(),
        edition.publisher(),
        edition.publicationDate(),
        edition.pageCount(),
        edition.language(),
        edition.description(),
        isbn13.equals(derived) ? edition.isbn10() : Optional.empty(),
        isbn13,
        edition.cover());
  }

  /** Logs only the failure's type: its message could repeat the search text. */
  private static void logFailure(Throwable failure) {
    Throwable cause = failure.getCause() == null ? failure : failure.getCause();
    LOG.warnf("google_books_search_failed exception_class=%s", cause.getClass().getName());
  }

  private static String encoded(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private enum Outcome {
    READ,
    RATE_LIMITED,
    UNAVAILABLE
  }

  private record Batch(Outcome outcome, List<SelectedEdition> editions) {
    static Batch unread(Outcome outcome) {
      return new Batch(outcome, List.of());
    }
  }
}
