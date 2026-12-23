package com.albertoventurini.rosiesbooks.library.web;

import com.albertoventurini.rosiesbooks.library.persistence.ProviderBookAdditionService.AddedBook;
import com.albertoventurini.rosiesbooks.library.shelves.Shelf;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

record EditionSearchPage(
    EditionSearchForm search,
    String validationMessage,
    String failureMessage,
    String retryUrl,
    Optional<Results> results) {
  private static final int PAGE_SIZE = 20;

  static EditionSearchPage invalid(EditionSearchForm search) {
    return new EditionSearchPage(
        search, "Enter 2 to 200 characters of a title or author.", null, null, Optional.empty());
  }

  static EditionSearchPage failed(
      EditionSearchForm search, EditionSearchLocation location, String message) {
    return new EditionSearchPage(search, null, message, location.url(), Optional.empty());
  }

  static EditionSearchPage found(EditionSearchForm search, Results results) {
    return new EditionSearchPage(search, null, null, null, Optional.of(results));
  }

  public LibraryChrome chrome() {
    return LibraryChrome.inactive();
  }

  /** One page of matching editions, with the location of the page actually shown. */
  record Results(
      EditionSearchLocation location,
      int total,
      boolean partial,
      List<SelectedEdition> editions,
      Map<String, AddedBook> owned) {

    static Results page(
        EditionSearchLocation requested, List<SelectedEdition> matches, boolean partial) {
      int page = Math.min(requested.page(), pageCount(matches.size()));
      List<SelectedEdition> shown =
          matches.stream().skip((page - 1L) * PAGE_SIZE).limit(PAGE_SIZE).toList();
      return new Results(requested.atPage(page), matches.size(), partial, shown, Map.of());
    }

    Results withOwned(Map<String, AddedBook> books) {
      return new Results(location, total, partial, editions, books);
    }

    public int pages() {
      return pageCount(total);
    }

    public String heading() {
      return total == 1 ? "1 result" : total + " results";
    }

    public String previousUrl() {
      return location.page() > 1 ? location.atPage(location.page() - 1).url() : null;
    }

    public String nextUrl() {
      return location.page() < pages() ? location.atPage(location.page() + 1).url() : null;
    }

    public List<Row> rows() {
      return editions.stream()
          .map(edition -> Row.from(edition, owned.get(edition.providerEditionId()), location))
          .toList();
    }

    private static int pageCount(int total) {
      return Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
    }
  }

  record Row(
      String url,
      String title,
      String subtitle,
      String authors,
      String facts,
      String coverUrl,
      BookPlaceholder placeholder,
      String ownedShelf) {

    static Row from(SelectedEdition edition, AddedBook owned, EditionSearchLocation location) {
      return new Row(
          owned == null
              ? location.reviewUrl(edition.providerEditionId())
              : "/books/" + owned.id().value(),
          edition.title(),
          edition.subtitle().orElse(null),
          String.join(", ", edition.authors()),
          Stream.of(
                  edition.publisher(),
                  edition.publicationDate().map(date -> String.valueOf(date.year())),
                  edition.language().map(SearchLanguages::displayName))
              .flatMap(Optional::stream)
              .collect(Collectors.joining(" · ")),
          edition.cover().map(cover -> cover.value().toString()).orElse(null),
          BookPlaceholder.from(edition.title(), edition.authors()),
          owned == null ? null : heading(owned.state()));
    }

    private static String heading(String state) {
      return Arrays.stream(Shelf.values())
          .filter(shelf -> shelf.persistedState().equals(state))
          .findFirst()
          .orElseThrow()
          .heading();
    }
  }
}
