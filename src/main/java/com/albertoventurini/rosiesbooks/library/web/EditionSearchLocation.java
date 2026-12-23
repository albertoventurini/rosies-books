package com.albertoventurini.rosiesbooks.library.web;

import com.albertoventurini.rosiesbooks.provider.api.EditionQuery;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** One page of title and author results, rebuilt from request values so links stay local. */
record EditionSearchLocation(String query, String language, int page) {

  static Optional<EditionSearchLocation> from(
      String query, String language, String page, SearchLanguages languages) {
    return EditionQuery.parse(query)
        .map(valid ->
            new EditionSearchLocation(
                valid.text(), languages.parse(language).orElse(""), pageNumber(page)));
  }

  EditionSearchLocation atPage(int number) {
    return new EditionSearchLocation(query, language, number);
  }

  public String url() {
    return "/books/new/search?" + parameters();
  }

  String reviewUrl(String providerEditionId) {
    return "/books/new/editions/" + encoded(providerEditionId) + "?" + parameters();
  }

  private String parameters() {
    return "q=" + encoded(query) + "&language=" + encoded(language) + "&page=" + page;
  }

  private static int pageNumber(String submitted) {
    try {
      return Math.max(1, Integer.parseInt(submitted));
    } catch (NumberFormatException invalid) {
      return 1;
    }
  }

  private static String encoded(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
