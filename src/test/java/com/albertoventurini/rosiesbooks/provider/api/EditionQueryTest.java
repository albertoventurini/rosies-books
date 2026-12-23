package com.albertoventurini.rosiesbooks.provider.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EditionQueryTest {
  private static final SelectedEdition ORIENT_EXPRESS =
      edition("Murder on the Orient Express", "A Hercule Poirot Mystery", "Agatha Christie");

  @Test
  void matchesTitleAuthorOrAMixWithPartialWordsInAnyOrder() {
    for (String text :
        List.of(
            "murder on the orient express",
            "agatha chris",
            "agatha christie murder on the ori",
            "ORIENT christie",
            "poirot")) assertTrue(new EditionQuery(text).matches(ORIENT_EXPRESS), text);
  }

  @Test
  void rejectsAnEditionMissingAnyTypedWord() {
    assertFalse(new EditionQuery("agatha christie nile").matches(ORIENT_EXPRESS));
    assertFalse(new EditionQuery("rient").matches(ORIENT_EXPRESS));
  }

  @Test
  void ignoresAccentsAndPunctuation() {
    SelectedEdition perrin = edition("Cambiare l’acqua ai fiori", null, "Valérie Perrin");
    assertTrue(new EditionQuery("valerie l'acqua").matches(perrin));
    assertTrue(new EditionQuery("Valérie, acqua!").matches(perrin));
    assertTrue(new EditionQuery("obrien").matches(edition("Title", null, "Flann O'Brien")));
  }

  @Test
  void findsInitialsTypedWithoutPunctuation() {
    assertTrue(
        new EditionQuery("jrr tolkien").matches(edition("The Hobbit", null, "J. R. R. Tolkien")));
    assertTrue(
        new EditionQuery("jrr tolkien").matches(edition("The Hobbit", null, "J.R.R. Tolkien")));
  }

  @Test
  void normalizesWhitespaceAndRejectsUnusableText() {
    assertEquals("deon meyer", new EditionQuery("  deon \n meyer ").text());
    assertEquals(200, new EditionQuery("x".repeat(200)).text().length());
    assertEquals(Optional.empty(), EditionQuery.parse(null));
    assertEquals(Optional.empty(), EditionQuery.parse(" a "));
    assertEquals(Optional.empty(), EditionQuery.parse("?! --"));
    assertEquals(Optional.empty(), EditionQuery.parse("x".repeat(201)));
  }

  private static SelectedEdition edition(String title, String subtitle, String author) {
    return new SelectedEdition(
        "googlebooks",
        "id",
        title,
        Optional.ofNullable(subtitle),
        List.of(author),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }
}
