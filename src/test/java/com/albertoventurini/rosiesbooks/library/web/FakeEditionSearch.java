package com.albertoventurini.rosiesbooks.library.web;

import com.albertoventurini.rosiesbooks.provider.api.EditionQuery;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearch;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearchResult;
import com.albertoventurini.rosiesbooks.provider.api.IsbnLookupResult;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import io.quarkus.test.Mock;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Replaces the provider in every application test, so none of them can contact Google. */
@Mock
@ApplicationScoped
class FakeEditionSearch implements EditionSearch {
  private final List<String> searches = new ArrayList<>();
  private EditionSearchResult result;
  private IsbnLookupResult lookup;

  void reset() {
    searches.clear();
    lookup = null;
    finds();
  }

  void finds(SelectedEdition... editions) {
    result = new EditionSearchResult.Found(List.of(editions), false);
  }

  void answers(EditionSearchResult answer) {
    result = answer;
  }

  void looksUp(IsbnLookupResult answer) {
    lookup = answer;
  }

  List<String> searches() {
    return List.copyOf(searches);
  }

  @Override
  public EditionSearchResult search(EditionQuery query, Optional<String> language) {
    searches.add(query.text() + "/" + language.orElse(""));
    return result;
  }

  @Override
  public IsbnLookupResult find(String id) {
    if (lookup != null) return lookup;
    return ((EditionSearchResult.Found) result)
        .editions().stream()
            .filter(edition -> edition.providerEditionId().equals(id))
            .<IsbnLookupResult>map(IsbnLookupResult.Found::new)
            .findFirst()
            .orElseGet(IsbnLookupResult.NotFound::new);
  }
}
