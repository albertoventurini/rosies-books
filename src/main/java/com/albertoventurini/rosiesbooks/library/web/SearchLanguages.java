package com.albertoventurini.rosiesbooks.library.web;

import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** The configured languages by which title and author results can be narrowed. */
@ApplicationScoped
class SearchLanguages {
  private final List<String> codes;

  SearchLanguages(
      @ConfigProperty(name = "rosies-books.title-search.languages") List<String> codes) {
    Set<String> known = Set.of(Locale.getISOLanguages());
    for (String code : codes)
      if (!known.contains(code))
        throw new IllegalArgumentException(
            "rosies-books.title-search.languages must contain two-letter language codes");
    this.codes = List.copyOf(codes);
  }

  /** Returns the submitted language only when it is one of the offered choices. */
  Optional<String> parse(String submitted) {
    return codes.stream().filter(code -> code.equals(submitted)).findFirst();
  }

  List<Option> options(String selected) {
    return codes.stream()
        .map(code -> new Option(code, displayName(code), code.equals(selected)))
        .toList();
  }

  static String displayName(String languageTag) {
    String name = Locale.forLanguageTag(languageTag).getDisplayLanguage(Locale.ENGLISH);
    return name.isBlank() ? languageTag : name;
  }

  record Option(String code, String label, boolean selected) {}
}
