# Title and author search — specification

Status: specification and design approved on 2026-12-23. Implemented as milestone task 7-6.

## Goal

From Add Book, a user can find a book by title, author, or a mix of both, pick one edition from a
paginated list, and continue in the existing review step. ISBN lookup, barcode scanning, and manual
entry keep working as they do today. This is separate from private-library search (`/search`).

## Provider

Google Books supplies title/author search. There is no Open Library fallback for this search; ISBN
lookup keeps its existing Google-first, Open Library fallback order.

Measured on 2026-12-23 with 12 queries, several of them for Italian or recent books:

| | Google Books | Open Library |
|---|---|---|
| Editions from the other catalogue that were found | 38 of 42 | 75 of 202 |

Of 240 Google results, 202 had an ISBN-13, 209 a cover, and 182 a description. Google returned at
most 20 results per request, and its reported totals changed between pages.

## Search

- One "Title or author" box accepts a title, an author, or a mix. Words may be partial.
- Surrounding and repeated whitespace is ignored. A query needs at least 2 and at most 200
  characters; otherwise the page explains the problem and calls no provider.
- An optional language filter defaults to "Any language". The other choices come from an application
  property, initially English and Italian. An unknown language value behaves as "Any language".
- The application applies the language filter itself, because Google's own language option returned
  other languages when measured. Editions with no recorded language appear only under "Any language".
- Search is a GET, so Back, reload, and links work. It changes no state.

## Results

- Each result is one concrete edition: cover or placeholder, title, subtitle, authors, publisher,
  year, and language when known. Editions are not grouped or silently chosen for the user.
- Google volumes without an identifier, a title, or any author are left out, as the library requires
  them.
- Only editions containing every typed word are shown, in Google's order. A typed word matches the
  start of any word in the title, subtitle, or authors, ignoring case, accents, and punctuation.
- Google has no query option that does this reliably for a mix of title and author, so the
  application requests Google's first 100 results (five concurrent requests of 20) and filters them.
  An application property sets the number of requests, initially five.
- Consequently a misspelled word, or a title known only in translation, may give no results. Matches
  beyond the results requested are not shown.

## Pagination

- 20 results per page, with the total number shown, "Page 1 of 2", and Previous and Next links.
- The filtered list is kept in memory briefly, so changing page is fast and the order is stable.
  When it has expired, the search runs again.
- Previous and Next keep the query and language. A page number out of range shows the nearest page.

## Picking a result

- Picking a result opens the existing review step: details are read-only, and the user chooses the
  shelf and dates. Details can be edited after saving, as today.
- The picked edition is fetched again by its Google Books ID, because that record is usually more
  complete. Details such as publisher, year, or page count can therefore differ from the result list.
- The review links back to the same results page. "Add & scan next" is offered only for ISBN lookup.
- If the edition is already known to the application, its stored canonical data is used unchanged.

## Editions already in the library

- A result that is an edition the current user owns is labelled with its shelf, and picking it opens
  the user's existing book.
- Matching uses ISBN-13 or the Google Books ID only, never similar titles or authors.
- Only the current user's library is checked. Another user's ownership is never revealed.

## Editions without an ISBN

- They can be picked and added, identified by provider name and provider edition ID.
- The existing identity rules still apply: ISBN-13 first, then provider identity, and never a fuzzy
  merge.

## Failures

| Situation | What the user sees |
|---|---|
| No full match | A message, with the query kept, suggesting fewer words, and a link to manual entry |
| Some of the requests fail | The matches found, with a note that some may be missing; not kept in memory |
| Google limits every request | "Temporarily limited", with retry and manual entry |
| Every request times out, errors, or is malformed | "Temporarily unavailable", with retry and manual entry |
| Picked edition cannot be fetched, or its review has expired | A message, with a way to search again |

Timeouts, the single retry on a 5xx response, and the handling of 429 match the ISBN adapter.

## Privacy and quality

- Queries, the API key, and ownership matches are never written to application logs.
- Result covers load lazily from the provider without a referrer, as the review cover does today.
  Accepted covers are still stored locally.
- Every step works without JavaScript.
- Automated tests use fixtures and never call Google. They include negative cross-user tests for the
  "in your library" label.

## Out of scope

Grouping editions by work, editing details before saving, sorting options, saved or recent searches,
suggestions while typing, and searching the provider from private-library search.
