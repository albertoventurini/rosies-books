package com.albertoventurini.rosiesbooks.provider.googlebooks;

import com.albertoventurini.rosiesbooks.provider.api.Isbn10;
import com.albertoventurini.rosiesbooks.provider.api.Isbn13;
import com.albertoventurini.rosiesbooks.provider.api.IsbnLookupResult;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import org.jboss.logging.Logger;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Google Books HTTP/JSON adapter; Google representations remain in this package. */
@ApplicationScoped
public class GoogleBooksIsbnEditionLookup {
  private static final Logger LOG = Logger.getLogger(GoogleBooksIsbnEditionLookup.class);
  private final HttpClient client;
  private final ObjectMapper json;
  private final URI baseUrl;
  private final Duration requestTimeout;
  private final String apiKey;
  private final boolean logFullExceptionDetails;

  @Inject
  GoogleBooksIsbnEditionLookup(GoogleBooksConfig config, ObjectMapper json) {
    this(
        HttpClient.newBuilder().connectTimeout(config.connectTimeout()).build(),
        json,
        config.baseUrl(),
        config.connectTimeout(),
        config.requestTimeout(),
        config.apiKey(),
        config.logFullExceptionDetails());
  }

  GoogleBooksIsbnEditionLookup(
      HttpClient client,
      ObjectMapper json,
      URI baseUrl,
      Duration connectTimeout,
      Duration requestTimeout,
      String apiKey,
      boolean logFullExceptionDetails) {
    if (apiKey == null || apiKey.isBlank())
      throw new IllegalArgumentException("Google Books API key is required");
    this.client = client;
    this.json = json;
    this.baseUrl = baseUrl.toString().endsWith("/") ? baseUrl : URI.create(baseUrl + "/");
    this.requestTimeout = requestTimeout;
    this.apiKey = apiKey;
    this.logFullExceptionDetails = logFullExceptionDetails;
  }

  public IsbnLookupResult lookup(Isbn13 isbn) {
    try {
      HttpResponse<String> response = send(isbn);
      IsbnLookupResult outcome = responseOutcome(response);
      if (outcome != null) return outcome;
      for (JsonNode volume : json.readTree(response.body()).path("items")) {
        IsbnLookupResult selected = selectedEdition(isbn, volume);
        if (selected instanceof IsbnLookupResult.Found) return selected;
      }
      return new IsbnLookupResult.NotFound();
    } catch (JacksonException | IOException malformed) {
      logFailure(malformed);
      return new IsbnLookupResult.MalformedResponse();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      logFailure(interrupted);
      return new IsbnLookupResult.Unavailable();
    } catch (RuntimeException unavailable) {
      logFailure(unavailable);
      return new IsbnLookupResult.Unavailable();
    }
  }

  private HttpResponse<String> send(Isbn13 isbn) throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(
                baseUrl.resolve(
                    "volumes?q="
                        + encoded("isbn:" + isbn.value())
                        + "&printType=books&maxResults=10&key="
                        + encoded(apiKey)))
            .timeout(requestTimeout)
            .GET()
            .build();
    HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() >= 500)
      response = client.send(request, HttpResponse.BodyHandlers.ofString());
    return response;
  }

  private void logFailure(Exception failure) {
    if (logFullExceptionDetails) {
      LOG.warn("Google Books ISBN lookup failed", failure);
    } else {
      LOG.warnf("google_books_isbn_lookup_failed exception_class=%s", failure.getClass().getName());
    }
  }

  private static IsbnLookupResult responseOutcome(HttpResponse<String> response) {
    return switch (response.statusCode()) {
      case 200 -> null;
      case 429 -> new IsbnLookupResult.RateLimited(GoogleBooksResponses.retryAfter(response));
      default -> new IsbnLookupResult.Unavailable();
    };
  }

  private static IsbnLookupResult selectedEdition(Isbn13 requested, JsonNode volume) {
    JsonNode identifiers = volume.path("volumeInfo").path("industryIdentifiers");
    if (!matches(
        requested,
        GoogleBooksResponses.isbn10(identifiers),
        GoogleBooksResponses.isbn13(identifiers))) return new IsbnLookupResult.NotFound();
    return GoogleBooksResponses.edition(volume)
        .<IsbnLookupResult>map(IsbnLookupResult.Found::new)
        .orElseGet(IsbnLookupResult.MalformedResponse::new);
  }

  private static boolean matches(
      Isbn13 requested, Optional<Isbn10> isbn10, Optional<Isbn13> isbn13) {
    return isbn13.map(value -> value.value().equals(requested.value())).orElse(false)
        || isbn10.map(value -> value.toIsbn13().value().equals(requested.value())).orElse(false);
  }

  private static String encoded(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
