package com.albertoventurini.rosiesbooks.library.web;

import com.albertoventurini.rosiesbooks.identity.api.CurrentUser;
import com.albertoventurini.rosiesbooks.identity.api.CurrentUserProvider;
import com.albertoventurini.rosiesbooks.library.persistence.ProviderBookAdditionService;
import com.albertoventurini.rosiesbooks.provider.api.EditionQuery;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearch;
import com.albertoventurini.rosiesbooks.provider.api.EditionSearchResult;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Optional;
import org.jboss.resteasy.reactive.RestQuery;

/** Lists provider editions matching a title, an author, or a mix of both. */
@Path("/books/new/search")
class EditionSearchResource {
  private final CurrentUserProvider currentUsers;
  private final EditionSearch provider;
  private final ProviderBookAdditionService library;
  private final SearchLanguages languages;

  EditionSearchResource(
      CurrentUserProvider currentUsers,
      EditionSearch provider,
      ProviderBookAdditionService library,
      SearchLanguages languages) {
    this.currentUsers = currentUsers;
    this.provider = provider;
    this.library = library;
    this.languages = languages;
  }

  @GET
  @Produces(MediaType.TEXT_HTML)
  public Response search(@RestQuery String q, @RestQuery String language, @RestQuery String page) {
    CurrentUser owner =
        currentUsers
            .currentUser()
            .orElseThrow(() ->
                new WebApplicationException(Response.status(Response.Status.UNAUTHORIZED).build()));
    Optional<EditionSearchLocation> requested =
        EditionSearchLocation.from(q, language, page, languages);
    if (requested.isEmpty())
      return page(
          Response.Status.BAD_REQUEST,
          EditionSearchPage.invalid(new EditionSearchForm(q, languages.options(language))));

    EditionSearchLocation location = requested.get();
    EditionSearchForm form =
        new EditionSearchForm(location.query(), languages.options(location.language()));
    EditionSearchResult result =
        provider.search(new EditionQuery(location.query()), languages.parse(location.language()));
    return page(
        Response.Status.OK,
        switch (result) {
          case EditionSearchResult.Found found -> {
            var results =
                EditionSearchPage.Results.page(location, found.editions(), found.partial());
            yield EditionSearchPage.found(
                form, results.withOwned(library.findOwned(owner, results.editions())));
          }
          case EditionSearchResult.RateLimited ignored ->
              EditionSearchPage.failed(form, location, "Book search is temporarily limited.");
          case EditionSearchResult.Unavailable ignored ->
              EditionSearchPage.failed(form, location, "Book search is temporarily unavailable.");
        });
  }

  private static Response page(Response.Status status, EditionSearchPage page) {
    return Response.status(status).entity(ProviderBookTemplates.editions(page)).build();
  }
}
