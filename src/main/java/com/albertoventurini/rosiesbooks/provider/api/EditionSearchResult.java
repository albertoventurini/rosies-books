package com.albertoventurini.rosiesbooks.provider.api;

import java.util.List;

/** Provider-neutral outcomes of a title or author search. */
public sealed interface EditionSearchResult
    permits EditionSearchResult.Found,
        EditionSearchResult.RateLimited,
        EditionSearchResult.Unavailable {
  /**
   * The matching editions, possibly none.
   *
   * @param partial whether part of the provider's results could not be read
   */
  record Found(List<SelectedEdition> editions, boolean partial) implements EditionSearchResult {
    public Found {
      editions = List.copyOf(editions);
    }
  }

  record RateLimited() implements EditionSearchResult {}

  record Unavailable() implements EditionSearchResult {}
}
