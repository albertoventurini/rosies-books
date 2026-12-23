package com.albertoventurini.rosiesbooks.library.persistence;

import static com.albertoventurini.rosiesbooks.library.persistence.jooq.Tables.COVER_ASSET;
import static com.albertoventurini.rosiesbooks.library.persistence.jooq.Tables.EDITION;
import static com.albertoventurini.rosiesbooks.library.persistence.jooq.Tables.EDITION_AUTHOR;
import static com.albertoventurini.rosiesbooks.library.persistence.jooq.Tables.USER_EDITION;

import com.albertoventurini.rosiesbooks.identity.api.CurrentUser;
import com.albertoventurini.rosiesbooks.library.internal.CanonicalIsbns;
import com.albertoventurini.rosiesbooks.library.internal.EditionId;
import com.albertoventurini.rosiesbooks.library.internal.EditionMetadata;
import com.albertoventurini.rosiesbooks.library.internal.Finished;
import com.albertoventurini.rosiesbooks.library.internal.Isbn13;
import com.albertoventurini.rosiesbooks.library.internal.Reading;
import com.albertoventurini.rosiesbooks.library.internal.ReadingState;
import com.albertoventurini.rosiesbooks.library.internal.ToRead;
import com.albertoventurini.rosiesbooks.library.internal.UserEditionId;
import com.albertoventurini.rosiesbooks.provider.api.SelectedEdition;
import com.albertoventurini.rosiesbooks.provider.api.TrustedCoverReference;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Row2;
import org.jooq.impl.DSL;

/** Persists an accepted provider result without ever refreshing an existing canonical edition. */
@ApplicationScoped
public class ProviderBookAdditionService {
  private final DSLContext dsl;
  private final EditionRepository editions;
  private final Clock clock;

  ProviderBookAdditionService(DSLContext dsl, EditionRepository editions, Clock clock) {
    this.dsl = dsl;
    this.editions = editions;
    this.clock = clock;
  }

  public Optional<LocalEdition> findByIsbn13(String normalizedIsbn13) {
    return editions.findByIsbn(Isbn13.parse(normalizedIsbn13)).map(this::localEdition);
  }

  public Optional<LocalEdition> findLocal(UUID editionId) {
    return editions.find(new EditionId(editionId)).map(this::localEdition);
  }

  /** Finds the stored edition a provider result refers to: by ISBN-13, then provider identity. */
  public Optional<LocalEdition> findLocal(SelectedEdition selected) {
    return selected
        .isbn13()
        .flatMap(isbn -> editions.findByIsbn(Isbn13.parse(isbn.value())))
        .or(() -> findByProvider(selected.providerName(), selected.providerEditionId()))
        .map(this::localEdition);
  }

  private LocalEdition localEdition(Edition edition) {
    var row =
        dsl.select(EDITION.TRUSTED_COVER_SOURCE, COVER_ASSET.SHA256)
            .from(EDITION)
            .leftJoin(COVER_ASSET)
            .on(COVER_ASSET.ID.eq(EDITION.COVER_ASSET_ID))
            .where(EDITION.ID.eq(edition.id().value()))
            .fetchSingle();
    return LocalEdition.from(
        edition,
        Optional.ofNullable(row.get(EDITION.TRUSTED_COVER_SOURCE)),
        row.get(COVER_ASSET.SHA256));
  }

  /**
   * Finds which provider results the current user already has, keyed by provider edition ID.
   *
   * <p>Only exact identifiers count, and only this user's library is read.
   */
  public Map<String, AddedBook> findOwned(CurrentUser owner, List<SelectedEdition> selected) {
    Objects.requireNonNull(owner, "owner");
    if (selected.isEmpty()) return Map.of();
    List<String> isbns =
        selected.stream()
            .flatMap(edition -> edition.isbn13().stream())
            .map(isbn -> isbn.value())
            .toList();
    List<Row2<String, String>> identities =
        selected.stream()
            .map(edition -> DSL.row(edition.providerName(), edition.providerEditionId()))
            .toList();
    var rows =
        dsl.select(
                USER_EDITION.ID,
                USER_EDITION.STATE,
                EDITION.ID,
                EDITION.ISBN_13,
                EDITION.PROVIDER_NAME,
                EDITION.PROVIDER_EDITION_ID)
            .from(USER_EDITION)
            .join(EDITION)
            .on(EDITION.ID.eq(USER_EDITION.EDITION_ID))
            .where(USER_EDITION.USER_ID.eq(owner.id().value()))
            .and(
                EDITION
                    .ISBN_13
                    .in(isbns)
                    .or(DSL.row(EDITION.PROVIDER_NAME, EDITION.PROVIDER_EDITION_ID).in(identities)))
            .fetch();
    Map<String, AddedBook> byIsbn = new HashMap<>();
    Map<List<String>, AddedBook> byIdentity = new HashMap<>();
    for (var row : rows) {
      AddedBook book =
          new AddedBook(
              new UserEditionId(row.get(USER_EDITION.ID)),
              row.get(USER_EDITION.STATE),
              row.get(EDITION.ID));
      byIsbn.put(row.get(EDITION.ISBN_13), book);
      byIdentity.put(
          Arrays.asList(row.get(EDITION.PROVIDER_NAME), row.get(EDITION.PROVIDER_EDITION_ID)),
          book);
    }
    Map<String, AddedBook> owned = new HashMap<>();
    for (SelectedEdition edition : selected) {
      AddedBook book =
          edition
              .isbn13()
              .map(isbn -> byIsbn.get(isbn.value()))
              .orElseGet(() ->
                  byIdentity.get(List.of(edition.providerName(), edition.providerEditionId())));
      if (book != null) owned.put(edition.providerEditionId(), book);
    }
    return Map.copyOf(owned);
  }

  public Optional<StoredCover> localCover(UUID editionId) {
    return dsl.select(COVER_ASSET.CONTENT, COVER_ASSET.MIME_TYPE)
        .from(EDITION)
        .join(COVER_ASSET)
        .on(COVER_ASSET.ID.eq(EDITION.COVER_ASSET_ID))
        .where(EDITION.ID.eq(editionId))
        .fetchOptional(
            row -> new StoredCover(row.get(COVER_ASSET.CONTENT), row.get(COVER_ASSET.MIME_TYPE)));
  }

  @Transactional
  public AddedBook addLocal(CurrentUser owner, UUID editionId, ReadingState state) {
    Objects.requireNonNull(owner, "owner");
    Objects.requireNonNull(editionId, "editionId");
    lock("local:" + editionId);
    if (editions.find(new EditionId(editionId)).isEmpty()) throw new StaleReviewException();
    return link(owner, editionId, state);
  }

  @Transactional
  public AddedBook addProvider(CurrentUser owner, ProviderCandidate candidate, ReadingState state) {
    Objects.requireNonNull(owner, "owner");
    Objects.requireNonNull(candidate, "candidate");
    Objects.requireNonNull(state, "state");
    lock(
        "provider:"
            + candidate.lookupIsbn13()
            + ':'
            + candidate.providerName()
            + ':'
            + candidate.providerEditionId());
    Optional<Edition> byIsbn = candidate.isbn13().flatMap(editions::findByIsbn);
    Optional<Edition> byProvider =
        findByProvider(candidate.providerName(), candidate.providerEditionId());
    if (byIsbn.isPresent()
        && byProvider.isPresent()
        && !byIsbn.get().id().equals(byProvider.get().id()))
      throw new IdentifierConflictException();
    Edition edition = byIsbn.or(() -> byProvider).orElseGet(() -> create(candidate));
    return link(owner, edition.id().value(), state);
  }

  private Edition create(ProviderCandidate candidate) {
    EditionMetadata metadata = candidate.metadata();
    CanonicalIsbns isbns = new CanonicalIsbns(metadata.isbn10(), candidate.isbn13());
    Instant now = Instant.now(clock);
    Edition edition =
        new Edition(
            new EditionId(UUID.randomUUID()),
            isbns,
            candidate.providerName(),
            candidate.providerEditionId(),
            metadata.title(),
            metadata.subtitle().orElse(null),
            metadata.authors(),
            metadata.format().orElse(null),
            metadata.publisher().orElse(null),
            metadata
                .publicationDate()
                .orElse(
                    com.albertoventurini.rosiesbooks.library.internal.PartialPublicationDate
                        .unknown()),
            metadata.pageCount().orElse(null),
            metadata.language().orElse(null),
            metadata.description().orElse(null),
            null,
            MetadataOrigin.PROVIDER,
            now,
            now);
    editions.create(edition);
    return edition;
  }

  private Optional<Edition> findByProvider(String name, String id) {
    return dsl.select(EDITION.ID)
        .from(EDITION)
        .where(EDITION.PROVIDER_NAME.eq(name).and(EDITION.PROVIDER_EDITION_ID.eq(id)))
        .fetchOptional(row -> new EditionId(row.get(EDITION.ID)))
        .flatMap(editions::find);
  }

  private AddedBook link(CurrentUser owner, UUID editionId, ReadingState state) {
    AddedBook existing =
        dsl.select(USER_EDITION.ID, USER_EDITION.STATE)
            .from(USER_EDITION)
            .where(
                USER_EDITION
                    .USER_ID
                    .eq(owner.id().value())
                    .and(USER_EDITION.EDITION_ID.eq(editionId)))
            .fetchOne(row ->
                new AddedBook(
                    new UserEditionId(row.get(USER_EDITION.ID)),
                    row.get(USER_EDITION.STATE),
                    editionId));
    if (existing != null) return existing;
    StateColumns fields = columns(state);
    var canonical =
        dsl.select(EDITION.TITLE).from(EDITION).where(EDITION.ID.eq(editionId)).fetchSingle();
    String authors =
        String.join(
            " ",
            dsl.select(EDITION_AUTHOR.NAME)
                .from(EDITION_AUTHOR)
                .where(EDITION_AUTHOR.EDITION_ID.eq(editionId))
                .orderBy(EDITION_AUTHOR.POSITION)
                .fetch(EDITION_AUTHOR.NAME));
    Instant now = Instant.now(clock);
    UUID id = UUID.randomUUID();
    var inserted =
        dsl.insertInto(USER_EDITION)
            .set(USER_EDITION.ID, id)
            .set(USER_EDITION.USER_ID, owner.id().value())
            .set(USER_EDITION.EDITION_ID, editionId)
            .set(USER_EDITION.STATE, fields.state())
            .set(USER_EDITION.STARTED_ON, fields.startedOn())
            .set(USER_EDITION.FINISHED_ON, fields.finishedOn())
            .set(USER_EDITION.PRIVATE_NOTES, (String) null)
            .set(USER_EDITION.EFFECTIVE_TITLE_SEARCH, canonical.value1())
            .set(USER_EDITION.EFFECTIVE_AUTHORS_SEARCH, authors)
            .set(USER_EDITION.CREATED_AT, now.atOffset(ZoneOffset.UTC))
            .set(USER_EDITION.UPDATED_AT, now.atOffset(ZoneOffset.UTC))
            .onConflict(USER_EDITION.USER_ID, USER_EDITION.EDITION_ID)
            .doNothing()
            .returning(USER_EDITION.ID, USER_EDITION.STATE)
            .fetchOne(row ->
                new AddedBook(
                    new UserEditionId(row.get(USER_EDITION.ID)),
                    row.get(USER_EDITION.STATE),
                    editionId));
    if (inserted != null) return inserted;
    return Objects.requireNonNull(
        dsl.select(USER_EDITION.ID, USER_EDITION.STATE)
            .from(USER_EDITION)
            .where(
                USER_EDITION
                    .USER_ID
                    .eq(owner.id().value())
                    .and(USER_EDITION.EDITION_ID.eq(editionId)))
            .fetchOne(row ->
                new AddedBook(
                    new UserEditionId(row.get(USER_EDITION.ID)),
                    row.get(USER_EDITION.STATE),
                    editionId)));
  }

  private void lock(String key) {
    dsl.fetch("select pg_advisory_xact_lock(hashtextextended(?, 0))", key);
  }

  private static StateColumns columns(ReadingState state) {
    return switch (state) {
      case ToRead ignored -> new StateColumns("TO_READ", null, null);
      case Reading reading -> new StateColumns("READING", reading.startedOn(), null);
      case Finished finished ->
          new StateColumns("FINISHED", finished.startedOn().orElse(null), finished.finishedOn());
    };
  }

  /**
   * A provider edition accepted by the user.
   *
   * @param lookupIsbn13 the edition's ISBN-13, or null when it is known only by provider identity
   */
  public record ProviderCandidate(
      String lookupIsbn13,
      String providerName,
      String providerEditionId,
      EditionMetadata metadata,
      Optional<TrustedCoverReference> cover) {
    public ProviderCandidate {
      providerName =
          providerName == null ? "" : providerName.strip().toLowerCase(java.util.Locale.ROOT);
      providerEditionId = providerEditionId == null ? "" : providerEditionId.strip();
      Objects.requireNonNull(metadata);
      Objects.requireNonNull(cover);
      if (providerName.isEmpty() || providerEditionId.isEmpty())
        throw new IllegalArgumentException("Provider identity is required");
      if (lookupIsbn13 != null) Isbn13.parse(lookupIsbn13);
    }

    Optional<Isbn13> isbn13() {
      return Optional.ofNullable(lookupIsbn13).map(Isbn13::parse);
    }

    public ProviderCandidate(
        String lookupIsbn13,
        String providerName,
        String providerEditionId,
        EditionMetadata metadata) {
      this(lookupIsbn13, providerName, providerEditionId, metadata, Optional.empty());
    }
  }

  public record LocalEdition(
      UUID id,
      EditionMetadata metadata,
      boolean hasCover,
      Optional<TrustedCoverReference> trustedCoverSource,
      String coverHash) {
    static LocalEdition from(Edition edition, Optional<String> source, String coverHash) {
      return new LocalEdition(
          edition.id().value(),
          edition.metadata(),
          edition.coverAssetId() != null,
          source.flatMap(value -> {
            try {
              return Optional.of(new TrustedCoverReference(java.net.URI.create(value)));
            } catch (IllegalArgumentException ignored) {
              return Optional.empty();
            }
          }),
          coverHash);
    }
  }

  public record StoredCover(byte[] content, String mimeType) {
    public StoredCover {
      content = content.clone();
    }

    @Override
    public byte[] content() {
      return content.clone();
    }
  }

  public record AddedBook(UserEditionId id, String state, UUID editionId) {}

  public static class StaleReviewException extends RuntimeException {}

  public static class IdentifierConflictException extends RuntimeException {}

  private record StateColumns(String state, LocalDate startedOn, LocalDate finishedOn) {}
}
