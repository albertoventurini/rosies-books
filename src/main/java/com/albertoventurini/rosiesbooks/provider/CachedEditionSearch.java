package com.albertoventurini.rosiesbooks.provider;

import com.albertoventurini.rosiesbooks.provider.api.EditionQuery;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearch;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearchResult;
import com.albertoventurini.rosiesbooks.provider.api.IsbnLookupResult;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import com.albertoventurini.rosiesbooks.provider.googlebooks.GoogleBooksEditionSearch;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * Briefly remembers complete searches so that paging is fast and stable.
 *
 * <p>Entries hold provider data only, never who searched or who owns an edition.
 */
@ApplicationScoped
public class CachedEditionSearch implements EditionSearch {
  private static final int CAPACITY = 50;
  private static final Duration LIFETIME = Duration.ofMinutes(10);

  private final Function<EditionQuery, EditionSearchResult> search;
  private final Function<String, IsbnLookupResult> find;
  private final Clock clock;
  private final Map<String, Remembered> entries =
      new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Remembered> eldest) {
          return size() > CAPACITY;
        }
      };

  @Inject
  CachedEditionSearch(GoogleBooksEditionSearch googleBooks, Clock clock) {
    this(googleBooks::search, googleBooks::find, clock);
  }

  CachedEditionSearch(
      Function<EditionQuery, EditionSearchResult> search,
      Function<String, IsbnLookupResult> find,
      Clock clock) {
    this.search = search;
    this.find = find;
    this.clock = clock;
  }

  @Override
  public EditionSearchResult search(EditionQuery query, Optional<String> language) {
    EditionSearchResult result = everyLanguage(query);
    if (language.isEmpty() || !(result instanceof EditionSearchResult.Found found)) return result;
    List<SelectedEdition> editions =
        found.editions().stream()
            .filter(edition ->
                edition.language().filter(value -> speaks(value, language.get())).isPresent())
            .toList();
    if (editions.isEmpty() && found.partial()) return new EditionSearchResult.Unavailable();
    return new EditionSearchResult.Found(editions, found.partial());
  }

  @Override
  public IsbnLookupResult find(String providerEditionId) {
    return find.apply(providerEditionId);
  }

  private EditionSearchResult everyLanguage(EditionQuery query) {
    String key = query.text().toLowerCase(Locale.ROOT);
    Instant now = clock.instant();
    synchronized (entries) {
      Remembered entry = entries.get(key);
      if (entry != null && now.isBefore(entry.expiresAt())) return entry.result();
    }
    EditionSearchResult result = search.apply(query);
    if (result instanceof EditionSearchResult.Found found && !found.partial()) {
      synchronized (entries) {
        entries.put(key, new Remembered(found, now.plus(LIFETIME)));
      }
    }
    return result;
  }

  /** Treats a regional code such as {@code en-GB} as its language. */
  private static boolean speaks(String recorded, String language) {
    return Locale.forLanguageTag(recorded).getLanguage().equals(language);
  }

  private record Remembered(EditionSearchResult.Found result, Instant expiresAt) {}
}
