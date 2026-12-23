package com.albertoventurini.rosiesbooks.provider.api;

import java.util.Optional;

/** Finds concrete provider editions by title or author. */
public interface EditionSearch {
  /**
   * Returns only editions containing every word of the query, in the provider's order.
   *
   * @param language a two-letter code; editions without a recorded language never match one
   */
  EditionSearchResult search(EditionQuery query, Optional<String> language);

  /** Returns the provider's full record of one edition found by {@link #search}. */
  IsbnLookupResult find(String providerEditionId);
}
