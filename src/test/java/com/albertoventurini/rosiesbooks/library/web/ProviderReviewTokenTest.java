package com.albertoventurini.rosiesbooks.library.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ProviderReviewTokenTest {
  private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");
  private static final SelectedEdition EDITION =
      new SelectedEdition(
          "googlebooks",
          "volume",
          "Title",
          Optional.empty(),
          List.of("Author"),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty());

  @Test
  void acceptsAnEditionWithoutAnIsbn() {
    AcceptedProviderReview provider =
        tokens(NOW).accept(tokens(NOW).issue(null, EDITION)).orElseThrow();
    assertNull(provider.lookupIsbn());
    assertEquals(EDITION, provider.edition());

    UUID local = UUID.randomUUID();
    assertEquals(
        local,
        tokens(NOW).accept(tokens(NOW).issueLocal(null, local)).orElseThrow().localEditionId());
  }

  @Test
  void rejectsAnExpiredOrAlteredReview() {
    String token = tokens(NOW).issue(null, EDITION);

    assertTrue(tokens(NOW.plus(Duration.ofMinutes(11))).accept(token).isEmpty());
    assertTrue(tokens(NOW).accept("x" + token).isEmpty());
    assertTrue(tokens(NOW).accept(null).isEmpty());
  }

  private static ProviderReviewToken tokens(Instant now) {
    return new ProviderReviewToken(
        new JsonMapper(), Clock.fixed(now, ZoneOffset.UTC), "test-secret", Duration.ofMinutes(10));
  }
}
