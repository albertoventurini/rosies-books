package com.albertoventurini.rosiesbooks.library.web;

import java.util.List;

/** The title or author box and its language choices. */
record EditionSearchForm(String query, List<SearchLanguages.Option> languages) {
  EditionSearchForm {
    query = query == null ? "" : query;
    languages = List.copyOf(languages);
  }

  public boolean anyLanguage() {
    return languages.stream().noneMatch(SearchLanguages.Option::selected);
  }
}
