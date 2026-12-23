package com.albertoventurini.rosiesbooks.library.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SearchLanguagesTest {
  @Test
  void offersOnlyConfiguredLanguagesInTheirConfiguredOrder() {
    SearchLanguages languages = new SearchLanguages(List.of("it", "es"));

    assertEquals(
        List.of("Italian", "Spanish"),
        languages.options("es").stream().map(SearchLanguages.Option::label).toList());
    assertEquals(Optional.of("es"), languages.parse("es"));
    assertEquals(Optional.empty(), languages.parse("en"));
    assertEquals(Optional.empty(), languages.parse(null));
  }

  @Test
  void rejectsAMisconfiguredLanguage() {
    assertThrows(IllegalArgumentException.class, () -> new SearchLanguages(List.of("english")));
  }

  @Test
  void namesProviderLanguagesAndKeepsUnknownCodes() {
    assertEquals("Portuguese", SearchLanguages.displayName("pt-BR"));
    assertEquals("un", SearchLanguages.displayName("un"));
  }
}
