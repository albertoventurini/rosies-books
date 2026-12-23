package com.albertoventurini.rosiesbooks.provider.api;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/** A whitespace-normalized title, author, or mixed search whose words may be partial. */
public record EditionQuery(String text) {
  public static final int MIN_LENGTH = 2;
  public static final int MAX_LENGTH = 200;

  public EditionQuery {
    text = text == null ? "" : text.strip().replaceAll("\\s+", " ");
    if (text.length() < MIN_LENGTH || text.length() > MAX_LENGTH || words(text).isEmpty())
      throw new IllegalArgumentException("Search text must contain 2 to 200 characters");
  }

  /** Whether every typed word starts some word of the edition's title, subtitle, or authors. */
  public boolean matches(SelectedEdition edition) {
    List<String> candidates =
        Stream.of(
                Stream.of(edition.title()), edition.subtitle().stream(), edition.authors().stream())
            .flatMap(part -> part)
            .flatMap(part -> searchableWords(part).stream())
            .toList();
    return words(text).stream()
        .allMatch(word -> candidates.stream().anyMatch(candidate -> candidate.startsWith(word)));
  }

  /** Adds unpunctuated spellings, so "obrien" finds O'Brien and "jrr" finds J. R. R. */
  private static List<String> searchableWords(String value) {
    List<String> separate = words(value);
    List<String> result = new ArrayList<>(separate);
    result.addAll(words(value.replaceAll("['’]", "")));
    StringBuilder initials = new StringBuilder();
    for (String word : separate) {
      if (word.length() == 1) {
        initials.append(word);
      } else {
        result.add(initials.toString());
        initials.setLength(0);
      }
    }
    result.add(initials.toString());
    return result;
  }

  private static List<String> words(String value) {
    String unaccented =
        Normalizer.normalize(value, Normalizer.Form.NFKD)
            .replaceAll("\\p{M}+", "")
            .toLowerCase(Locale.ROOT);
    return Arrays.stream(unaccented.split("[^\\p{L}\\p{N}]+"))
        .filter(word -> !word.isEmpty())
        .toList();
  }

  public static Optional<EditionQuery> parse(String submitted) {
    try {
      return Optional.of(new EditionQuery(submitted));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }
}
