package com.albertoventurini.rosiesbooks.library.web;

import static com.albertoventurini.rosiesbooks.library.persistence.jooq.Tables.EDITION;
import static com.albertoventurini.rosiesbooks.library.persistence.jooq.Tables.USER_EDITION;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.albertoventurini.rosiesbooks.identity.internal.DevelopmentUser;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearchResult;
import com.albertoventurini.rosiesbooks.provider.api.Isbn13;
import com.albertoventurini.rosiesbooks.provider.api.IsbnLookupResult;
import com.albertoventurini.rosiesbooks.provider.api.PartialPublicationDate;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import com.albertoventurini.rosiesbooks.provider.api.TrustedCoverReference;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@QuarkusTest
class EditionSearchResourceTest {
  private static final String ISBN = "9780306406157";

  @Inject DSLContext dsl;
  @Inject FakeEditionSearch google;

  @BeforeEach
  void prepare() {
    dsl.execute(
        "truncate table user_edition_author_override, user_edition_metadata_override,"
            + " user_edition, edition_author, edition restart identity cascade");
    google.reset();
  }

  @Test
  void offersTitleSearchBesideIsbnLookupScanningAndManualEntry() {
    as(DevelopmentUser.READER_ONE)
        .get("/books/new")
        .then()
        .statusCode(200)
        .body(containsString("action=\"/books/new/search\" method=\"get\""))
        .body(containsString("Title or author"))
        .body(containsString("<option value=\"\" selected>Any language</option>"))
        .body(containsString("<option value=\"en\">English</option>"))
        .body(containsString("<option value=\"it\">Italian</option>"))
        .body(containsString("action=\"/books/new/lookup\""))
        .body(containsString("id=\"scan-barcode\""))
        .body(containsString("Enter book manually"));
  }

  @Test
  void listsEditionDetailsAndKeepsTheSearch() {
    google.finds(
        edition(
            "volume-1",
            ISBN,
            "Murder <on> the Links",
            Optional.of("A Poirot Mystery"),
            Optional.of("Publisher"),
            "en"));

    search("  christie   murder ", "en", null)
        .statusCode(200)
        .body(containsString("value=\"christie murder\""))
        .body(containsString("<option value=\"en\" selected>English</option>"))
        .body(containsString("1 result<"))
        .body(containsString("Murder &lt;on&gt; the Links"))
        .body(containsString("A Poirot Mystery"))
        .body(containsString("Agatha Christie"))
        .body(containsString("Publisher · 1923 · English"))
        .body(containsString("src=\"https://books.google.com/cover?id=volume-1\""))
        .body(containsString("referrerpolicy=\"no-referrer\""))
        .body(containsString("loading=\"lazy\""))
        .body(
            containsString(
                "href=\"/books/new/editions/volume-1?q=christie+murder&amp;language=en&amp;page=1\""))
        .body(not(containsString("In your library")))
        .body(not(containsString("Page 1 of")));
    assertEquals(List.of("christie murder/en"), google.searches());
  }

  @Test
  void showsAPlaceholderAndOnlyKnownDetails() {
    google.finds(bare("volume-1", null, "Untitled facts"));

    search("untitled", null, null)
        .body(containsString("book-placeholder"))
        .body(not(containsString("<img")))
        .body(not(containsString("edition-facts")));
  }

  @Test
  void pagesTwentyAtATimeWithTotalsAndClampsThePageNumber() {
    google.finds(
        IntStream.rangeClosed(1, 41)
            .mapToObj(index -> bare("volume-" + index, null, "Book number " + index + "."))
            .toArray(SelectedEdition[]::new));

    search("book & number", null, null)
        .body(containsString("41 results"))
        .body(containsString("Page 1 of 3"))
        .body(containsString("Book number 20."))
        .body(not(containsString("Book number 21.")))
        .body(not(containsString(">Previous<")))
        .body(
            containsString(
                "href=\"/books/new/search?q=book+%26+number&amp;language=&amp;page=2\""));
    search("book number", null, "2")
        .body(containsString("Page 2 of 3"))
        .body(containsString("Book number 21."))
        .body(containsString(">Previous<"))
        .body(containsString(">Next<"));
    for (String last : List.of("3", "99"))
      search("book number", null, last)
          .body(containsString("Page 3 of 3"))
          .body(containsString("Book number 41."))
          .body(not(containsString(">Next<")));
    for (String first : List.of("0", "-4", "x", "99999999999"))
      search("book number", null, first).body(containsString("Page 1 of 3"));
  }

  @Test
  void explainsUnusableTextWithoutCallingTheProvider() {
    for (String text : List.of("", "a", "?!", "x".repeat(201)))
      search(text, null, null)
          .statusCode(400)
          .body(containsString("Enter 2 to 200 characters"))
          .body(containsString("Enter book manually"));
    assertTrue(google.searches().isEmpty());
  }

  @Test
  void treatsAnUnknownLanguageAsAnyLanguage() {
    google.finds(bare("volume-1", null, "Title"));

    search("title", "xx", null)
        .statusCode(200)
        .body(containsString("<option value=\"\" selected>Any language</option>"));
    assertEquals(List.of("title/"), google.searches());
  }

  @Test
  void distinguishesNoBooksRateLimitingFailureAndPartialResults() {
    google.finds();
    search("no such", null, null)
        .statusCode(200)
        .body(containsString("No books found"))
        .body(containsString("value=\"no such\""))
        .body(containsString("Enter book manually"));

    google.answers(new EditionSearchResult.RateLimited());
    search("title", null, null)
        .body(containsString("Book search is temporarily limited."))
        .body(containsString("Try again"))
        .body(not(containsString("No books found")));

    google.answers(new EditionSearchResult.Unavailable());
    search("title", null, null)
        .body(containsString("Book search is temporarily unavailable."))
        .body(containsString("Try again"));

    google.answers(new EditionSearchResult.Found(List.of(bare("volume-1", null, "Title")), true));
    search("title", null, null).body(containsString("Some results may be missing."));
  }

  @Test
  void marksOnlyTheCurrentUsersEditionsAndOpensTheirBook() {
    SelectedEdition edition = bare("volume-1", null, "Shared title");
    google.finds(edition);
    String book = addFromSearch(DevelopmentUser.READER_ONE, "volume-1", "TO_READ");

    search("shared", null, null)
        .body(containsString("In your library: To Read"))
        .body(containsString("href=\"" + book + "\""));
    as(DevelopmentUser.READER_ONE)
        .get("/books/new/editions/volume-1")
        .then()
        .statusCode(303)
        .header("Location", endsWith(book));

    String body =
        as(DevelopmentUser.READER_TWO)
            .queryParam("q", "shared")
            .get("/books/new/search")
            .then()
            .statusCode(200)
            .body(not(containsString("In your library")))
            .extract()
            .asString();
    assertTrue(!body.contains(book));
    as(DevelopmentUser.READER_TWO)
        .get("/books/new/editions/volume-1")
        .then()
        .statusCode(200)
        .body(containsString("Shared title"))
        .body(not(containsString("In your library")));
  }

  @Test
  void reviewsThePickedEditionWithoutChangingAnything() {
    google.finds(edition("volume-1", ISBN, "Title", Optional.empty(), Optional.empty(), "en"));

    as(DevelopmentUser.READER_ONE)
        .urlEncodingEnabled(false)
        .get("/books/new/editions/volume-1?q=some+title&language=en&page=2")
        .then()
        .statusCode(200)
        .body(containsString("href=\"/books/new/search?q=some+title&amp;language=en&amp;page=2\""))
        .body(containsString("Back to results"))
        .body(containsString(ISBN))
        .body(containsString("name=\"reviewToken\""))
        .body(containsString(">Add book</button>"))
        .body(not(containsString("confirm-and-scan-next")))
        .body(not(containsString("id=\"isbn-lookup-form\"")));
    assertEquals(0, dsl.fetchCount(EDITION));
    assertEquals(0, dsl.fetchCount(USER_EDITION));
  }

  @Test
  void addsAPickedEditionWithoutAnIsbn() {
    google.finds(bare("volume-1", null, "No ISBN"));

    String book = addFromSearch(DevelopmentUser.READER_ONE, "volume-1", "TO_READ");

    var stored = dsl.selectFrom(EDITION).fetchSingle();
    assertNull(stored.get(EDITION.ISBN_13));
    assertEquals("volume-1", stored.get(EDITION.PROVIDER_EDITION_ID));
    as(DevelopmentUser.READER_ONE).get(book).then().statusCode(200).body(containsString("No ISBN"));
  }

  @Test
  void usesTheStoredEditionWhenAnotherUserAlreadyAddedIt() {
    google.finds(bare("volume-1", null, "Stored title"));
    addFromSearch(DevelopmentUser.READER_ONE, "volume-1", "TO_READ");
    google.finds(bare("volume-1", null, "Changed upstream"));

    as(DevelopmentUser.READER_TWO)
        .get("/books/new/editions/volume-1")
        .then()
        .body(containsString("Stored title"))
        .body(not(containsString("Changed upstream")));
    addFromSearch(DevelopmentUser.READER_TWO, "volume-1", "TO_READ");

    assertEquals(1, dsl.fetchCount(EDITION));
    assertEquals(2, dsl.fetchCount(USER_EDITION));
  }

  @Test
  void keepsTheWayBackWhenTheReviewIsInvalidOrExpired() {
    google.finds(bare("volume-1", null, "Title"));
    String token = reviewToken(DevelopmentUser.READER_ONE, "volume-1");

    for (String[] attempt : new String[][] {{token, "FINISHED"}, {"expired", "TO_READ"}})
      as(DevelopmentUser.READER_ONE)
          .contentType("application/x-www-form-urlencoded")
          .formParam("reviewToken", attempt[0])
          .formParam("intent", "confirm")
          .formParam("state", attempt[1])
          .formParam("finishedOn", "not-a-date")
          .formParam("q", "some title")
          .formParam("language", "it")
          .formParam("page", "2")
          .post("/books/new/add")
          .then()
          .statusCode(400)
          .body(
              containsString("href=\"/books/new/search?q=some+title&amp;language=it&amp;page=2\""))
          .body(not(containsString("Look up the ISBN again")));
    assertEquals(0, dsl.fetchCount(USER_EDITION));
  }

  @Test
  void explainsAPickedEditionThatCannotBeFetched() {
    google.finds();
    review("gone").body(containsString("This book is no longer available."));
    google.looksUp(new IsbnLookupResult.RateLimited(Optional.empty()));
    review("gone").body(containsString("Book search is temporarily limited."));
    google.looksUp(new IsbnLookupResult.Unavailable());
    review("gone").body(containsString("Book search is temporarily unavailable."));
  }

  private ValidatableResponse review(String id) {
    return as(DevelopmentUser.READER_ONE)
        .get("/books/new/editions/" + id + "?q=title&language=&page=1")
        .then()
        .statusCode(200)
        .body(containsString("Back to results"))
        .body(not(containsString("name=\"reviewToken\"")));
  }

  private static ValidatableResponse search(String text, String language, String page) {
    RequestSpecification request = as(DevelopmentUser.READER_ONE).queryParam("q", text);
    if (language != null) request.queryParam("language", language);
    if (page != null) request.queryParam("page", page);
    return request.get("/books/new/search").then();
  }

  private static String addFromSearch(DevelopmentUser user, String id, String state) {
    Response added =
        as(user)
            .contentType("application/x-www-form-urlencoded")
            .formParam("reviewToken", reviewToken(user, id))
            .formParam("intent", "confirm")
            .formParam("state", state)
            .post("/books/new/add");
    assertEquals(303, added.statusCode());
    return URI.create(added.header("Location")).getPath();
  }

  private static String reviewToken(DevelopmentUser user, String id) {
    return as(user)
        .get("/books/new/editions/" + id)
        .then()
        .statusCode(200)
        .extract()
        .asString()
        .replaceAll("(?s).*name=\"reviewToken\" value=\"([^\"]+)\".*", "$1");
  }

  private static RequestSpecification as(DevelopmentUser user) {
    return given().redirects().follow(false).cookie("rosies-dev-user", user.alias());
  }

  private static SelectedEdition bare(String id, String isbn, String title) {
    return new SelectedEdition(
        "googlebooks",
        id,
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
        Optional.ofNullable(isbn).map(Isbn13::new),
        Optional.empty());
  }

  private static SelectedEdition edition(
      String id,
      String isbn,
      String title,
      Optional<String> subtitle,
      Optional<String> publisher,
      String language) {
    return new SelectedEdition(
        "googlebooks",
        id,
        title,
        subtitle,
        List.of("Agatha Christie"),
        Optional.empty(),
        publisher,
        Optional.of(PartialPublicationDate.year(1923)),
        Optional.empty(),
        Optional.of(language),
        Optional.empty(),
        Optional.empty(),
        Optional.of(new Isbn13(isbn)),
        Optional.of(
            new TrustedCoverReference(URI.create("https://books.google.com/cover?id=" + id))));
  }
}
