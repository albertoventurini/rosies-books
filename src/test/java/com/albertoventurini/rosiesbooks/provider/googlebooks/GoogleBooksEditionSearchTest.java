package com.albertoventurini.rosiesbooks.provider.googlebooks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.albertoventurini.rosiesbooks.provider.api.EditionQuery;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearchResult;
import com.albertoventurini.rosiesbooks.provider.api.IsbnLookupResult;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class GoogleBooksEditionSearchTest {
  private static final EditionQuery QUERY = new EditionQuery("christie murder");

  private final Queue<String> requests = new ConcurrentLinkedQueue<>();
  private HttpServer server;
  private ExecutorService executor;

  @BeforeEach
  void startServer() throws Exception {
    server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    executor = Executors.newCachedThreadPool();
    server.setExecutor(executor);
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
    executor.shutdownNow();
  }

  @Test
  void readsEveryBatchConcurrentlyAndKeepsUniqueFullMatchesInProviderOrder() {
    CountDownLatch allArrived = new CountDownLatch(3);
    volumes((exchange, start) -> {
      allArrived.countDown();
      assertTrue(await(allArrived), "batches must be requested concurrently");
      respond(
          exchange,
          200,
          switch (start) {
            case 0 -> items(volume("a", "Murder A"), volume("x", "Death on the Nile"));
            case 20 -> items(volume("b", "Murder B"), volume("a", "Murder A"));
            default -> items(volume("c", "The Murders"));
          });
    });

    EditionSearchResult.Found found = found(search(3).search(QUERY));

    assertEquals(List.of("a", "b", "c"), ids(found));
    assertFalse(found.partial());
    assertEquals(3, requests.size());
    assertTrue(
        requests.stream()
            .allMatch(request ->
                request.contains("q=christie murder")
                    && request.contains("maxResults=20")
                    && request.contains("printType=books")
                    && request.contains("key=test-api-key")));
  }

  @Test
  void leavesOutVolumesWithoutAnIdentifierTitleOrAuthor() {
    volumes((exchange, start) ->
        respond(
            exchange,
            200,
            items(
                "{\"volumeInfo\":{\"title\":\"Murder\",\"authors\":[\"Christie\"]}}",
                "{\"id\":\"no-title\",\"volumeInfo\":{\"authors\":[\"Christie\"]}}",
                "{\"id\":\"no-author\",\"volumeInfo\":{\"title\":\"Christie murder\"}}",
                volume("good", "Murder"))));

    assertEquals(List.of("good"), ids(found(search(1).search(QUERY))));
  }

  @Test
  void keepsMatchesButReportsPartialResultsWhenABatchFails() {
    volumes((exchange, start) -> {
      if (start == 0) respond(exchange, 200, items(volume("a", "Murder")));
      else respond(exchange, start == 20 ? 429 : 400, "{}");
    });

    EditionSearchResult.Found found = found(search(3).search(QUERY));

    assertEquals(List.of("a"), ids(found));
    assertTrue(found.partial());
  }

  @Test
  void doesNotClaimThereAreNoBooksWhenPartOfTheSearchFailed() {
    volumes((exchange, start) ->
        respond(exchange, start == 0 ? 200 : 400, start == 0 ? items() : "{}"));

    assertInstanceOf(EditionSearchResult.Unavailable.class, search(2).search(QUERY));
  }

  @Test
  void distinguishesAnEmptyResultRateLimitingAndMalformedResponses() {
    AtomicInteger status = new AtomicInteger(200);
    volumes((exchange, start) -> respond(exchange, status.get(), "{\"totalItems\":0}"));
    assertTrue(found(search(2).search(QUERY)).editions().isEmpty());
    status.set(429);
    assertInstanceOf(EditionSearchResult.RateLimited.class, search(2).search(QUERY));

    server.removeContext("/volumes");
    volumes((exchange, start) -> respond(exchange, 200, "<html>"));
    assertInstanceOf(EditionSearchResult.Unavailable.class, search(2).search(QUERY));
  }

  @Test
  void retriesAServerErrorOnce() {
    volumes((exchange, start) -> {
      if (requests.size() == 1) respond(exchange, 503, "");
      else respond(exchange, 200, items(volume("a", "Murder")));
    });

    assertEquals(List.of("a"), ids(found(search(1).search(QUERY))));
    assertEquals(2, requests.size());

    server.removeContext("/volumes");
    requests.clear();
    volumes((exchange, start) -> respond(exchange, 503, ""));
    assertInstanceOf(EditionSearchResult.Unavailable.class, search(1).search(QUERY));
    assertEquals(2, requests.size());
  }

  @Test
  void reportsATimeoutWithoutLoggingTheSearchOrKey() {
    StringBuilder log = new StringBuilder();
    Handler handler =
        new Handler() {
          @Override
          public void publish(LogRecord record) {
            log.append(record.getMessage())
                .append(java.util.Arrays.toString(record.getParameters()))
                .append(record.getThrown());
          }

          @Override
          public void flush() {}

          @Override
          public void close() {}
        };
    Logger logger = Logger.getLogger(GoogleBooksEditionSearch.class.getName());
    logger.addHandler(handler);
    try {
      volumes((exchange, start) -> await(new CountDownLatch(1), 1));
      GoogleBooksEditionSearch impatient =
          new GoogleBooksEditionSearch(
              HttpClient.newHttpClient(),
              new JsonMapper(),
              baseUrl(),
              Duration.ofMillis(100),
              "test-api-key",
              1);
      assertInstanceOf(EditionSearchResult.Unavailable.class, impatient.search(QUERY));
    } finally {
      logger.removeHandler(handler);
    }
    assertTrue(log.toString().contains("google_books_search_failed"), log.toString());
    assertFalse(log.toString().contains("christie"));
    assertFalse(log.toString().contains("test-api-key"));
  }

  @Test
  void derivesAMissingIsbn13AndDropsAConflictingIsbn10() {
    volumes((exchange, start) ->
        respond(
            exchange,
            200,
            items(
                volume("ten", "Murder", "ISBN_10", "0306406152"),
                volume("both", "Murder", "ISBN_13", "9780132350884", "ISBN_10", "0306406152"),
                volume("none", "Murder", "OTHER", "OCLC:1"))));

    List<SelectedEdition> editions = found(search(1).search(QUERY)).editions();

    assertEquals("9780306406157", editions.get(0).isbn13().orElseThrow().value());
    assertEquals("0306406152", editions.get(0).isbn10().orElseThrow().value());
    assertEquals("9780132350884", editions.get(1).isbn13().orElseThrow().value());
    assertTrue(editions.get(1).isbn10().isEmpty());
    assertTrue(editions.get(2).isbn13().isEmpty());
  }

  @Test
  void findsOneVolumeByItsIdentifier() {
    server.createContext(
        "/volumes/abc_-1",
        exchange -> {
          requests.add(exchange.getRequestURI().toString());
          respond(exchange, 200, volume("abc_-1", "Murder", "ISBN_10", "0306406152"));
        });

    IsbnLookupResult.Found found =
        assertInstanceOf(IsbnLookupResult.Found.class, search(1).find("abc_-1"));

    assertEquals("abc_-1", found.edition().providerEditionId());
    assertEquals("9780306406157", found.edition().isbn13().orElseThrow().value());
  }

  @Test
  void reportsAMissingLimitedOrMismatchedVolume() {
    AtomicInteger status = new AtomicInteger(404);
    server.createContext(
        "/volumes/abc", exchange -> respond(exchange, status.get(), volume("other", "Murder")));

    assertInstanceOf(IsbnLookupResult.NotFound.class, search(1).find("abc"));
    status.set(429);
    assertInstanceOf(IsbnLookupResult.RateLimited.class, search(1).find("abc"));
    status.set(500);
    assertInstanceOf(IsbnLookupResult.Unavailable.class, search(1).find("abc"));
    status.set(200);
    assertInstanceOf(IsbnLookupResult.MalformedResponse.class, search(1).find("abc"));
  }

  @Test
  void neverSendsAnUnsafeVolumeIdentifier() {
    volumes((exchange, start) -> respond(exchange, 200, items()));

    for (String id : List.of("", "../secrets", "a/b", "a?key=1", "x".repeat(65)))
      assertInstanceOf(IsbnLookupResult.NotFound.class, search(1).find(id));
    assertInstanceOf(IsbnLookupResult.NotFound.class, search(1).find(null));
    assertTrue(requests.isEmpty());
  }

  @Test
  void requiresAReasonableRequestCount() {
    assertThrows(IllegalArgumentException.class, () -> search(0));
    assertThrows(IllegalArgumentException.class, () -> search(11));
  }

  private interface Responder {
    void respond(HttpExchange exchange, int startIndex) throws IOException;
  }

  private void volumes(Responder responder) {
    server.createContext(
        "/volumes",
        exchange -> {
          String query =
              URLDecoder.decode(exchange.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
          requests.add(query);
          responder.respond(
              exchange, Integer.parseInt(query.replaceAll(".*startIndex=(\\d+).*", "$1")));
        });
  }

  private GoogleBooksEditionSearch search(int requestCount) {
    return new GoogleBooksEditionSearch(
        HttpClient.newHttpClient(),
        new JsonMapper(),
        baseUrl(),
        Duration.ofSeconds(5),
        "test-api-key",
        requestCount);
  }

  private URI baseUrl() {
    return URI.create("http://localhost:" + server.getAddress().getPort());
  }

  private static EditionSearchResult.Found found(EditionSearchResult result) {
    return assertInstanceOf(EditionSearchResult.Found.class, result);
  }

  private static List<String> ids(EditionSearchResult.Found found) {
    return found.editions().stream().map(SelectedEdition::providerEditionId).toList();
  }

  private static String items(String... volumes) {
    return "{\"items\":[" + String.join(",", volumes) + "]}";
  }

  private static String volume(String id, String title, String... identifiers) {
    StringBuilder isbns = new StringBuilder();
    for (int index = 0; index < identifiers.length; index += 2)
      isbns
          .append(index == 0 ? "" : ",")
          .append(
              "{\"type\":\"%s\",\"identifier\":\"%s\"}"
                  .formatted(identifiers[index], identifiers[index + 1]));
    return """
    {"id":"%s","volumeInfo":{"title":"%s","authors":["Agatha Christie"],"industryIdentifiers":[%s]}}
    """
        .formatted(id, title, isbns);
  }

  private static boolean await(CountDownLatch latch) {
    return await(latch, 3);
  }

  private static boolean await(CountDownLatch latch, int seconds) {
    try {
      return latch.await(seconds, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static void respond(HttpExchange exchange, int status, String body) throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
    if (bytes.length > 0) exchange.getResponseBody().write(bytes);
    exchange.close();
  }
}
