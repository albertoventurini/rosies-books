package com.albertoventurini.rosiesbooks.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.albertoventurini.rosiesbooks.provider.api.EditionQuery;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearchResult;
import com.albertoventurini.rosiesbooks.provider.api.IsbnLookupResult;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CachedEditionSearchTest {
  private static final EditionQuery QUERY = new EditionQuery("galgut promise");
  private static final Optional<String> ANY = Optional.empty();

  private final List<String> searches = new ArrayList<>();
  private final MovableClock clock = new MovableClock();
  private EditionSearchResult answer =
      new EditionSearchResult.Found(
          List.of(
              edition("en", "en"),
              edition("it", "it"),
              edition("gb", "en-GB"),
              edition("none", null)),
          false);

  @Test
  void reusesResultsAcrossPagesAndLanguagesUntilTheyExpire() {
    CachedEditionSearch search = search();

    assertEquals(List.of("en", "it", "gb", "none"), ids(search.search(QUERY, ANY)));
    assertEquals(List.of("en", "gb"), ids(search.search(QUERY, Optional.of("en"))));
    assertEquals(
        List.of("it"), ids(search.search(new EditionQuery("GALGUT promise"), Optional.of("it"))));
    assertEquals(1, searches.size());

    clock.advance(Duration.ofMinutes(10));
    search.search(QUERY, ANY);
    assertEquals(2, searches.size());
  }

  @Test
  void neverRemembersPartialResultsOrFailures() {
    CachedEditionSearch search = search();
    answer = new EditionSearchResult.Found(List.of(edition("en", "en")), true);
    search.search(QUERY, ANY);
    answer = new EditionSearchResult.Unavailable();
    assertInstanceOf(EditionSearchResult.Unavailable.class, search.search(QUERY, ANY));
    answer = new EditionSearchResult.RateLimited();
    assertInstanceOf(EditionSearchResult.RateLimited.class, search.search(QUERY, ANY));

    assertEquals(3, searches.size());
  }

  @Test
  void doesNotClaimALanguageHasNoBooksWhenResultsArePartial() {
    answer = new EditionSearchResult.Found(List.of(edition("en", "en")), true);

    assertInstanceOf(
        EditionSearchResult.Unavailable.class, search().search(QUERY, Optional.of("it")));
  }

  @Test
  void forgetsTheLeastRecentlyUsedSearchBeyondItsCapacity() {
    CachedEditionSearch search = search();
    for (int index = 0; index < 50; index++) search.search(new EditionQuery("query " + index), ANY);
    search.search(new EditionQuery("query 0"), ANY);
    search.search(new EditionQuery("one more"), ANY);
    assertEquals(51, searches.size());

    search.search(new EditionQuery("query 0"), ANY);
    assertEquals(51, searches.size());
    search.search(new EditionQuery("query 1"), ANY);
    assertEquals(52, searches.size());
  }

  private CachedEditionSearch search() {
    return new CachedEditionSearch(
        query -> {
          searches.add(query.text());
          return answer;
        },
        id -> new IsbnLookupResult.NotFound(),
        clock);
  }

  private static List<String> ids(EditionSearchResult result) {
    return assertInstanceOf(EditionSearchResult.Found.class, result).editions().stream()
        .map(SelectedEdition::providerEditionId)
        .toList();
  }

  private static SelectedEdition edition(String id, String language) {
    return new SelectedEdition(
        "googlebooks",
        id,
        "The Promise",
        Optional.empty(),
        List.of("Damon Galgut"),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.ofNullable(language),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  private static final class MovableClock extends Clock {
    private Instant now = Instant.parse("2026-12-23T10:00:00Z");

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public Instant instant() {
      return now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }
  }
}
