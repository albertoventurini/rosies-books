package com.albertoventurini.rosiesbooks.library.persistence;

import static com.albertoventurini.rosiesbooks.library.persistence.jooq.Tables.EDITION;
import static com.albertoventurini.rosiesbooks.library.persistence.jooq.Tables.USER_EDITION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.albertoventurini.rosiesbooks.identity.api.CurrentUser;
import com.albertoventurini.rosiesbooks.identity.internal.DevelopmentUser;
import com.albertoventurini.rosiesbooks.library.internal.EditionMetadata;
import com.albertoventurini.rosiesbooks.library.internal.Isbn13;
import com.albertoventurini.rosiesbooks.library.internal.ToRead;
import com.albertoventurini.rosiesbooks.library.persistence.ProviderBookAdditionService.AddedBook;
import com.albertoventurini.rosiesbooks.library.persistence.ProviderBookAdditionService.IdentifierConflictException;
import com.albertoventurini.rosiesbooks.library.persistence.ProviderBookAdditionService.ProviderCandidate;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
class ProviderBookAdditionServiceTest {
  private static final CurrentUser FIRST = DevelopmentUser.READER_ONE.currentUser();
  private static final CurrentUser SECOND = DevelopmentUser.READER_TWO.currentUser();
  private static final String ISBN = "9780306406157";
  private static final String OTHER_ISBN = "9780132350884";

  @Inject ProviderBookAdditionService additions;
  @Inject ManualBookAdditionService manualAdditions;
  @Inject DSLContext dsl;

  @BeforeEach
  void cleanLibrary() {
    dsl.execute(
        "truncate table user_edition_author_override, user_edition_metadata_override,"
            + " user_edition, edition_author, edition restart identity cascade");
  }

  @Test
  void createsAnIsbnEditionOnceAndLinksEachUserSeparately() {
    AddedBook added = add(FIRST, ISBN, "volume", "Original");
    AddedBook repeated = add(FIRST, ISBN, "volume", "Changed upstream");
    AddedBook other = add(SECOND, ISBN, "volume", "Changed upstream");

    var edition = dsl.selectFrom(EDITION).fetchSingle();
    assertEquals("Original", edition.get(EDITION.TITLE));
    assertEquals(ISBN, edition.get(EDITION.ISBN_13));
    assertEquals("googlebooks", edition.get(EDITION.PROVIDER_NAME));
    assertEquals("volume", edition.get(EDITION.PROVIDER_EDITION_ID));
    assertEquals("PROVIDER", edition.get(EDITION.METADATA_ORIGIN));
    assertEquals(added, repeated);
    assertNotEquals(added.id(), other.id());
    assertEquals(2, dsl.fetchCount(USER_EDITION));
  }

  @Test
  void prefersTheIsbnThenTheProviderIdentityAndRejectsAConflict() {
    AddedBook byIsbn = add(FIRST, ISBN, "first", "First");
    assertEquals(byIsbn, add(FIRST, ISBN, "unknown-volume", "First"));
    assertEquals(byIsbn, add(FIRST, OTHER_ISBN, "first", "First"));
    add(FIRST, OTHER_ISBN, "second", "Second");

    assertThrows(
        IdentifierConflictException.class, () -> add(FIRST, ISBN, "second", "Conflicting"));
  }

  @Test
  void addsAnEditionWithoutAnIsbnByItsProviderIdentityOnly() {
    manualAdditions.add(FIRST, UUID.randomUUID(), metadata("Same title", null), new ToRead());

    AddedBook added = add(FIRST, null, "volume", "Same title");
    AddedBook repeated = add(FIRST, null, "volume", "Same title");
    AddedBook different = add(FIRST, null, "another-volume", "Same title");
    AddedBook other = add(SECOND, null, "volume", "Same title");

    assertEquals(added, repeated);
    assertNotEquals(added.editionId(), different.editionId());
    assertEquals(added.editionId(), other.editionId());
    assertEquals(3, dsl.fetchCount(EDITION));
    assertNull(
        dsl.selectFrom(EDITION)
            .where(EDITION.ID.eq(added.editionId()))
            .fetchSingle(EDITION.ISBN_13));
  }

  @Test
  void findsOnlyTheCurrentUsersEditionsByIsbnOrProviderIdentity() {
    AddedBook byIsbn = add(FIRST, ISBN, "stored-under-another-id", "By ISBN");
    AddedBook byVolume = add(FIRST, null, "volume", "By volume");
    add(SECOND, OTHER_ISBN, "second-users", "Not mine");
    manualAdditions.add(FIRST, UUID.randomUUID(), metadata("Same title", null), new ToRead());

    var owned =
        additions.findOwned(
            FIRST,
            List.of(
                selected("listed", ISBN, "By ISBN"),
                selected("volume", null, "By volume"),
                selected("second-users", OTHER_ISBN, "Not mine"),
                selected("unknown", null, "Same title")));

    assertEquals(Map.of("listed", byIsbn, "volume", byVolume), owned);
    assertEquals(
        Map.of(), additions.findOwned(SECOND, List.of(selected("volume", null, "By volume"))));
    assertEquals(Map.of(), additions.findOwned(FIRST, List.of()));
  }

  @Test
  void findsAStoredEditionByIsbnBeforeProviderIdentity() {
    AddedBook byIsbn = add(FIRST, ISBN, "first", "First");
    AddedBook byVolume = add(FIRST, null, "second", "Second");

    assertEquals(
        byIsbn.editionId(),
        additions.findLocal(selected("second", ISBN, "Any")).orElseThrow().id());
    assertEquals(
        byVolume.editionId(),
        additions.findLocal(selected("second", null, "Any")).orElseThrow().id());
    assertEquals(
        "Second", additions.findLocal(byVolume.editionId()).orElseThrow().metadata().title());
    assertTrue(additions.findLocal(selected("unknown", null, "Second")).isEmpty());
    assertTrue(additions.findLocal(UUID.randomUUID()).isEmpty());
  }

  private static SelectedEdition selected(String volumeId, String isbn, String title) {
    return new SelectedEdition(
        "googlebooks",
        volumeId,
        title,
        Optional.empty(),
        List.of("Author"),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.ofNullable(isbn).map(com.albertoventurini.rosiesbooks.provider.api.Isbn13::new),
        Optional.empty());
  }

  private AddedBook add(CurrentUser owner, String isbn, String volumeId, String title) {
    return additions.addProvider(
        owner,
        new ProviderCandidate(isbn, "googlebooks", volumeId, metadata(title, isbn)),
        new ToRead());
  }

  private static EditionMetadata metadata(String title, String isbn) {
    return new EditionMetadata(
        title,
        Optional.empty(),
        List.of("Author"),
        Optional.empty(),
        Optional.empty(),
        Optional.ofNullable(isbn).map(Isbn13::parse),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }
}
