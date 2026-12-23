package com.albertoventurini.rosiesbooks.provider.googlebooks;

import com.albertoventurini.rosiesbooks.provider.api.Isbn10;
import com.albertoventurini.rosiesbooks.provider.api.Isbn13;
import com.albertoventurini.rosiesbooks.provider.api.PartialPublicationDate;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import com.albertoventurini.rosiesbooks.provider.api.TrustedCoverReference;
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** Normalizes the Google Books representations shared by the exact and text searches. */
final class GoogleBooksResponses {
  private static final Pattern LINE_BREAK = Pattern.compile("(?i)<br\\b[^>]*>");
  private static final Pattern PARAGRAPH_BREAK = Pattern.compile("(?i)</?(?:p|div)\\b[^>]*>");
  private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
  private static final Pattern PERIOD_BEFORE_LETTER = Pattern.compile("(?<=\\.)(?=\\p{L})");
  private static final Pattern WHITESPACE_AROUND_LINE_BREAK = Pattern.compile("[ \\t]*\\R[ \\t]*");
  private static final Pattern EXCESS_LINE_BREAKS = Pattern.compile("\\n{3,}");

  private GoogleBooksResponses() {}

  /** Normalizes one volume, or nothing when it lacks an identifier, a title, or any author. */
  static Optional<SelectedEdition> edition(JsonNode volume) {
    JsonNode info = volume.path("volumeInfo");
    String id = text(volume.path("id"));
    String title = text(info.path("title"));
    List<String> authors = strings(info.path("authors"));
    if (id == null || title == null || authors.isEmpty()) return Optional.empty();
    return Optional.of(
        new SelectedEdition(
            "googlebooks",
            id,
            title,
            optionalText(info.path("subtitle")),
            authors,
            Optional.empty(),
            optionalText(info.path("publisher")),
            publicationDate(info.path("publishedDate")),
            positiveInteger(info.path("pageCount")),
            optionalText(info.path("language")),
            description(info.path("description")),
            isbn10(info.path("industryIdentifiers")),
            isbn13(info.path("industryIdentifiers")),
            cover(info.path("imageLinks"))));
  }

  static Optional<Isbn10> isbn10(JsonNode values) {
    return identifier(values, "ISBN_10", Isbn10::new);
  }

  static Optional<Isbn13> isbn13(JsonNode values) {
    return identifier(values, "ISBN_13", Isbn13::new);
  }

  private static <T> Optional<T> identifier(
      JsonNode values, String type, java.util.function.Function<String, T> parser) {
    for (JsonNode value : values) {
      if (type.equals(text(value.path("type")))) {
        try {
          return Optional.of(parser.apply(text(value.path("identifier")).replaceAll("[-\\s]", "")));
        } catch (RuntimeException ignored) {
          return Optional.empty();
        }
      }
    }
    return Optional.empty();
  }

  private static Optional<TrustedCoverReference> cover(JsonNode links) {
    for (String size :
        List.of("extraLarge", "large", "medium", "small", "thumbnail", "smallThumbnail")) {
      String value = text(links.path(size));
      if (value == null) continue;
      try {
        return Optional.of(new TrustedCoverReference(httpsGoogleBooksUrl(value)));
      } catch (IllegalArgumentException ignored) {
        return Optional.empty();
      }
    }
    return Optional.empty();
  }

  private static URI httpsGoogleBooksUrl(String value) {
    URI uri = URI.create(value);
    if ("http".equalsIgnoreCase(uri.getScheme())
        && "books.google.com".equalsIgnoreCase(uri.getHost()))
      return URI.create("https" + value.substring(4));
    return uri;
  }

  private static Optional<Integer> positiveInteger(JsonNode node) {
    return node.canConvertToInt() && node.asInt() > 0
        ? Optional.of(node.asInt())
        : Optional.empty();
  }

  private static Optional<PartialPublicationDate> publicationDate(JsonNode node) {
    String value = text(node);
    if (value == null) return Optional.empty();
    java.util.regex.Matcher match =
        java.util.regex.Pattern.compile("^(\\d{4})(?:-(\\d{2})(?:-(\\d{2}))?)?$").matcher(value);
    if (!match.matches()) return Optional.empty();
    try {
      int year = Integer.parseInt(match.group(1));
      if (match.group(2) == null) return Optional.of(PartialPublicationDate.year(year));
      if (match.group(3) == null)
        return Optional.of(
            PartialPublicationDate.yearMonth(year, Integer.parseInt(match.group(2))));
      return Optional.of(
          PartialPublicationDate.full(
              year, Integer.parseInt(match.group(2)), Integer.parseInt(match.group(3))));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  private static List<String> strings(JsonNode values) {
    java.util.ArrayList<String> result = new java.util.ArrayList<>();
    for (JsonNode value : values) {
      String text = text(value);
      if (text != null) result.add(text);
    }
    return result;
  }

  private static String text(JsonNode node) {
    return node != null && node.isString() && !node.asString().isBlank()
        ? node.asString().strip()
        : null;
  }

  private static Optional<String> optionalText(JsonNode node) {
    return Optional.ofNullable(text(node));
  }

  private static Optional<String> description(JsonNode node) {
    return optionalText(node).map(GoogleBooksResponses::plainTextDescription);
  }

  private static String plainTextDescription(String description) {
    return EXCESS_LINE_BREAKS
        .matcher(
            WHITESPACE_AROUND_LINE_BREAK
                .matcher(
                    PERIOD_BEFORE_LETTER
                        .matcher(
                            HTML_TAG
                                .matcher(
                                    PARAGRAPH_BREAK
                                        .matcher(LINE_BREAK.matcher(description).replaceAll("\n"))
                                        .replaceAll("\n\n"))
                                .replaceAll(""))
                        .replaceAll("\n"))
                .replaceAll("\n"))
        .replaceAll("\n\n")
        .strip();
  }

  static Optional<Duration> retryAfter(HttpResponse<?> response) {
    Optional<String> header = response.headers().firstValue("Retry-After");
    try {
      return header.map(value -> Duration.ofSeconds(Long.parseLong(value)));
    } catch (RuntimeException ignored) {
      try {
        return header
            .map(value ->
                Duration.between(
                    Instant.now(),
                    ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()))
            .map(value -> value.isNegative() ? Duration.ZERO : value);
      } catch (RuntimeException invalid) {
        return Optional.empty();
      }
    }
  }
}
