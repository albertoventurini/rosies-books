package com.albertoventurini.rosiesbooks.provider.api;

/** Finds concrete provider editions by title or author. */
public interface EditionSearch {
  /** Returns only editions containing every word of the query, in the provider's order. */
  EditionSearchResult search(EditionQuery query);

  /** Returns the provider's full record of one edition found by {@link #search}. */
  IsbnLookupResult find(String providerEditionId);
}
