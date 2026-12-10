package es.ulpgc.bigdata.adapters.indexlocal;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoException;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.result.UpdateResult;
import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StaleTokenException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.bson.Document;
import org.bson.types.ObjectId;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * The index versions in MongoDB, as plan §7.3 lays them out (DR-07, FB-2). Both designs publish
 * with it: design A passes the {@link VersionArtifacts} that builds the version's copy (DR-08),
 * design B passes {@link VersionArtifacts#NONE}.
 *
 * <pre>
 * index_manifests  {_id: 42, books: [...], books_digest: "sha256:…", token: 17,
 *                   artifact: {file_id, sha256, bytes} (design A only),
 *                   published_by: "node-2", published_at: Date}          insert-only
 * index_meta       {_id: "CURRENT", version: 42, token: 17}
 * </pre>
 *
 * <p>Publishing V+1:
 * <ol>
 *   <li>{@link #fence} with the token: CURRENT.token becomes max(CURRENT.token, token), or the call
 *       fails if a newer token was seen;</li>
 *   <li>insert the manifest of V+1, which fails if that number already exists;</li>
 *   <li>compare-and-set {@code {_id: CURRENT, version: V, token ≤ t} → {version: V+1, token: t}}.</li>
 * </ol>
 * If 3 fails, a newer holder fenced the store meanwhile: {@link StaleTokenException}, and the
 * manifest of V+1 is an orphan that search never reads, because search only follows CURRENT.
 *
 * <p><b>Orphans.</b> A manifest is never modified. The only one ever deleted is an orphan: number
 * V+1 while CURRENT is V, left by a holder whose token is older than CURRENT's. Its compare-and-set
 * can never succeed and CURRENT never pointed to it, so deleting it frees the number for the
 * current holder; without that, the new holder would retry V+1 forever. An orphan with the
 * holder's own token (a publication of this node that crashed between 2 and 3) is deleted only
 * when it is older than {@link #ORPHAN_AFTER}; younger, it is a publication in progress and this
 * one waits for it.
 *
 * <p>Every write is {@code w: majority} and every read {@code majority} from the primary: a
 * version acknowledged here survives a failover, and a new primary never shows an older CURRENT.
 * Thread-safe: the state is in MongoDB.
 */
public final class MongoIndexPublisher implements IndexPublisher {

    public static final String MANIFESTS = "index_manifests";
    public static final String META = "index_meta";
    public static final String CURRENT = "CURRENT";

    /** An orphan of this same token older than this is a crashed publication, not one in progress. */
    static final Duration ORPHAN_AFTER = Duration.ofSeconds(30);
    /** The longest a publication keeps retrying while other publications take its version number. */
    private static final Duration GIVE_UP_AFTER = Duration.ofSeconds(60);

    private final MongoCollection<Document> manifests;
    private final MongoCollection<Document> meta;
    private final VersionArtifacts artifacts;
    private final Clock clock;
    private volatile boolean currentExists;

    public MongoIndexPublisher(MongoDatabase database, VersionArtifacts artifacts, Clock clock) {
        Objects.requireNonNull(database, "database");
        this.manifests = durable(database.getCollection(MANIFESTS));
        this.meta = durable(database.getCollection(META));
        this.artifacts = Objects.requireNonNull(artifacts, "artifacts");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    private static MongoCollection<Document> durable(MongoCollection<Document> collection) {
        return collection.withWriteConcern(WriteConcern.MAJORITY).withReadConcern(ReadConcern.MAJORITY)
                .withReadPreference(ReadPreference.primary());
    }

    @Override
    public void fence(FencingToken token) {
        token.requireRole(LeaseRole.PUBLISHER);
        onMongo(() -> {
            ensureCurrent();
            UpdateResult result = meta.updateOne(
                    Filters.and(Filters.eq("_id", CURRENT), Filters.lte("token", token.value())),
                    Updates.set("token", token.value()));
            if (result.getMatchedCount() == 0) {
                throw new StaleTokenException(token, number(readCurrent(), "token"));
            }
            return null;
        });
    }

    @Override
    public Manifest publish(Set<BookId> newBooks, FencingToken token) {
        Objects.requireNonNull(newBooks, "newBooks");
        fence(token);                    // checks the role, and an older token stops here
        return onMongo(() -> {
            Instant giveUp = Instant.now().plus(GIVE_UP_AFTER);
            while (Instant.now().isBefore(giveUp)) {
                Document current = readCurrent();
                long version = number(current, "version");
                long newest = number(current, "token");
                if (newest > token.value()) {
                    throw new StaleTokenException(token, newest);
                }
                Manifest base = version == 0 ? Manifest.EMPTY : load(version)
                        .orElseThrow(() -> new IndexUnavailableException("CURRENT is version " + version
                                + ", which has no manifest"));
                if (base.books().containsAll(newBooks)) {
                    return base;
                }
                SortedSet<BookId> books = new TreeSet<>(base.books());
                books.addAll(newBooks);
                Optional<IndexArtifact> artifact = artifacts.store(version + 1, books);
                // After the artifact is stored, which may take long in design A: published_at must
                // be the time of the insert, or a slow upload would look like a crashed orphan.
                // Milliseconds, which is what MongoDB keeps, so the manifest returned here equals
                // the one every reader gets.
                Manifest next = Manifest.published(version + 1, books, token.value(), token.holder(),
                        clock.instant().truncatedTo(ChronoUnit.MILLIS), artifact);
                if (!insert(next)) {
                    freeOrWaitFor(version + 1, version, token);
                    continue;
                }
                UpdateResult moved = meta.updateOne(Filters.and(Filters.eq("_id", CURRENT),
                                Filters.eq("version", version), Filters.lte("token", token.value())),
                        Updates.combine(Updates.set("version", next.version()), Updates.set("token", token.value())));
                if (moved.getMatchedCount() == 1) {
                    return next;
                }
                // Our V+1 is an orphan. The token moved past ours (the next read throws), or
                // CURRENT moved on: try again from the new CURRENT.
            }
            throw new StorageUnavailableException("index publication (version numbers kept being taken for "
                    + GIVE_UP_AFTER.toSeconds() + " s)");
        });
    }

    @Override
    public Manifest current() {
        return onMongo(() -> {
            Document current = meta.find(Filters.eq("_id", CURRENT)).first();
            long version = current == null ? 0 : number(current, "version");
            if (version == 0) {
                return Manifest.EMPTY;
            }
            return load(version).orElseThrow(() -> new IndexUnavailableException("CURRENT is version " + version
                    + ", which has no manifest"));
        });
    }

    @Override
    public Optional<Manifest> manifest(long version) {
        if (version == 0) {
            return Optional.of(Manifest.EMPTY);
        }
        return onMongo(() -> load(version));
    }

    // --- internals --------------------------------------------------------------------------

    /** CURRENT exists from the first call on: version 0, token 0 (plan §7.3). */
    private void ensureCurrent() {
        if (!currentExists) {
            try {
                meta.updateOne(Filters.eq("_id", CURRENT),
                        Updates.combine(Updates.setOnInsert("version", 0L), Updates.setOnInsert("token", 0L)),
                        new UpdateOptions().upsert(true));
            } catch (MongoWriteException e) {
                if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                    throw e;                                  // a concurrent upsert created it: fine
                }
            }
            currentExists = true;
        }
    }

    private Document readCurrent() {
        ensureCurrent();
        Document current = meta.find(Filters.eq("_id", CURRENT)).first();
        if (current == null) {
            throw new IllegalStateException(CURRENT + " disappeared from " + META);
        }
        return current;
    }

    /** @return false if the version number is taken */
    private boolean insert(Manifest manifest) {
        try {
            manifests.insertOne(ManifestDocuments.toDocument(manifest));
            return true;
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY) {
                return false;
            }
            throw e;
        }
    }

    /**
     * {@code version} is taken while CURRENT is {@code base}. Delete it if it is an orphan that can
     * never become current; otherwise another publication is in progress: let it finish.
     */
    private void freeOrWaitFor(long version, long base, FencingToken token) {
        Document taken = manifests.find(Filters.eq("_id", version)).first();
        if (taken == null) {
            return;                                           // deleted meanwhile: try again
        }
        long takenToken = number(taken, "token");
        boolean fencedOut = takenToken < token.value();
        boolean crashed = takenToken == token.value() && publishedAt(taken).plus(ORPHAN_AFTER).isBefore(clock.instant());
        if ((fencedOut || crashed) && number(readCurrent(), "version") == base) {
            manifests.deleteOne(Filters.and(Filters.eq("_id", version), Filters.eq("token", takenToken),
                    Filters.eq("published_at", taken.get("published_at"))));
            return;
        }
        try {
            Thread.sleep(2);                                  // a publication in progress: a few ms
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StorageUnavailableException("index publication (interrupted)", e);
        }
    }

    private Optional<Manifest> load(long version) {
        Document document = manifests.find(Filters.eq("_id", version)).first();
        return Optional.ofNullable(document).map(d -> ManifestDocuments.fromDocument(version, d));
    }

    private static Instant publishedAt(Document manifest) {
        Object at = manifest.get("published_at");
        return at instanceof Date date ? date.toInstant() : Instant.EPOCH;
    }

    private static long number(Document document, String field) {
        return document.get(field, Number.class).longValue();
    }

    private static <T> T onMongo(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (MongoException e) {
            throw new StorageUnavailableException("MongoDB", e);
        }
    }

    /** The manifest document of plan §7.3, the format that the readers of both designs read. */
    static final class ManifestDocuments {

        private ManifestDocuments() {
        }

        static Document toDocument(Manifest manifest) {
            Document document = new Document("_id", manifest.version())
                    .append("books", manifest.books().stream().map(BookId::value).toList())
                    .append("books_digest", manifest.booksDigest())
                    .append("token", manifest.token())
                    .append("published_by", manifest.publishedBy().value())
                    .append("published_at", Date.from(manifest.publishedAt()));
            manifest.artifact().ifPresent(artifact -> document.append("artifact",
                    new Document("file_id", ObjectId.isValid(artifact.location())
                            ? new ObjectId(artifact.location()) : artifact.location())
                            .append("sha256", artifact.sha256())
                            .append("bytes", artifact.bytes())));
            return document;
        }

        /** @throws IndexUnavailableException malformed, or its books do not match its digest */
        static Manifest fromDocument(long version, Document document) {
            try {
                List<BookId> books = document.getList("books", Number.class).stream()
                        .map(id -> new BookId(id.intValue())).toList();
                Document artifact = document.get("artifact", Document.class);
                Manifest manifest = Manifest.published(version, books, number(document, "token"),
                        new NodeId(document.getString("published_by")),
                        document.getDate("published_at").toInstant(),
                        Optional.ofNullable(artifact).map(a -> new IndexArtifact(a.get("file_id").toString(),
                                a.getString("sha256"), number(a, "bytes"))));
                if (!manifest.booksDigest().equals(document.getString("books_digest"))) {
                    throw new IndexUnavailableException("the books of version " + version + " do not match its digest");
                }
                return manifest;
            } catch (IllegalArgumentException | NullPointerException | ClassCastException e) {
                throw new IndexUnavailableException("malformed manifest of version " + version, e);
            }
        }
    }
}
