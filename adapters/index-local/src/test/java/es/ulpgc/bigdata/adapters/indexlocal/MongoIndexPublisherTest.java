package es.ulpgc.bigdata.adapters.indexlocal;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.core.application.contract.IndexPublisherContract;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StaleTokenException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link IndexPublisherContract} against a real MongoDB replica set (the CI starts one), plus what
 * only MongoDB can show: the documents of plan §7.3, several processes, orphans and outages.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class MongoIndexPublisherTest extends IndexPublisherContract {

    private final List<MongoClient> clients = new ArrayList<>();
    private String databaseName;

    /** Another process: its own client on the same database. */
    private MongoIndexPublisher process(MutableClock clock, VersionArtifacts artifacts) {
        MongoClient client = MongoClients.create(System.getenv("MONGO_URI"));
        clients.add(client);
        return new MongoIndexPublisher(client.getDatabase(databaseName), artifacts, clock);
    }

    private MongoDatabase database() {
        return clients.get(0).getDatabase(databaseName);
    }

    @Override
    protected IndexPublisher newPublisher(MutableClock clock) {
        databaseName = "publisher_test_" + UUID.randomUUID().toString().substring(0, 8);
        return process(clock, VersionArtifacts.NONE);
    }

    @AfterEach
    void dropDatabase() {
        if (!clients.isEmpty()) {
            database().drop();
        }
        clients.forEach(MongoClient::close);
    }

    // --- plan §7.3: the documents the readers read (MongoManifests in search-local) -------------

    @Test
    void theDocumentsAreThoseOfPlan73() {
        publisher.publish(books(2, 1), TOKEN_1);

        Document manifest = database().getCollection(MongoIndexPublisher.MANIFESTS).find().first();
        assertEquals(Set.of("_id", "books", "books_digest", "token", "published_by", "published_at"),
                manifest.keySet());
        assertEquals(1L, manifest.get("_id"));
        assertEquals(List.of(1, 2), manifest.getList("books", Integer.class));
        assertEquals(Manifest.digestOf(books(1, 2)), manifest.getString("books_digest"));
        assertEquals(TOKEN_1.value(), manifest.getLong("token"));
        assertEquals(NODE_1.value(), manifest.getString("published_by"));
        assertInstanceOf(Date.class, manifest.get("published_at"));

        Document current = database().getCollection(MongoIndexPublisher.META).find().first();
        assertEquals(new Document("_id", "CURRENT").append("version", 1L).append("token", TOKEN_1.value()), current);
    }

    @Test
    void designAStoresTheArtifactOfTheVersionInItsManifest() {
        ObjectId file = new ObjectId();
        String sha = Digests.sha256("the artifact");
        MongoIndexPublisher designA = process(clock, (version, all) ->
                Optional.of(new IndexArtifact(file.toHexString(), sha, 12)));

        Manifest v1 = designA.publish(books(1), TOKEN_1);

        assertEquals(Optional.of(new IndexArtifact(file.toHexString(), sha, 12)), v1.artifact());
        Document artifact = database().getCollection(MongoIndexPublisher.MANIFESTS).find().first()
                .get("artifact", Document.class);
        assertEquals(file, artifact.getObjectId("file_id"), "file_id is the GridFS id, as search-local reads it");
        assertEquals(v1, publisher.manifest(1).orElseThrow(), "another process reads the same manifest");
    }

    /** MongoDB keeps milliseconds: what publish returns must be what any process reads back. */
    @Test
    void thePublishedManifestIsExactlyTheOneReadBack() {
        java.time.Clock nanos = java.time.Clock.fixed(java.time.Instant.parse("2026-12-10T18:00:00.123456789Z"),
                java.time.ZoneOffset.UTC);
        MongoIndexPublisher precise = new MongoIndexPublisher(database(), VersionArtifacts.NONE, nanos);

        Manifest v1 = precise.publish(books(1), TOKEN_1);

        assertEquals(v1, process(clock, VersionArtifacts.NONE).manifest(1).orElseThrow());
        assertEquals(v1, precise.current());
    }

    /**
     * Design A may take long to upload the artifact. The manifest's published_at is the time of
     * the insert, not of the start: otherwise a concurrent publication of the same token would
     * take it for a crashed orphan and delete it before its compare-and-set.
     */
    @Test
    void publishedAtIsTakenAfterTheArtifactIsStored() {
        Duration upload = MongoIndexPublisher.ORPHAN_AFTER.plusSeconds(5);
        MongoIndexPublisher slowUpload = process(clock, (version, all) -> {
            clock.advance(upload);
            return Optional.empty();
        });
        java.time.Instant start = clock.instant();

        Manifest v1 = slowUpload.publish(books(1), TOKEN_1);

        assertEquals(start.plus(upload).truncatedTo(java.time.temporal.ChronoUnit.MILLIS), v1.publishedAt());
    }

    @Test
    void aTamperedManifestIsNotServed() {
        publisher.publish(books(1), TOKEN_1);
        database().getCollection(MongoIndexPublisher.MANIFESTS).updateOne(new Document("_id", 1L),
                new Document("$set", new Document("books", List.of(1, 2))));

        assertThrows(IndexUnavailableException.class, publisher::current);
    }

    // --- FB-2 across processes ------------------------------------------------------------

    /** Two processes, two holders: once the new one fenced, the old one publishes nothing. */
    @Test
    void aFenceInAnotherProcessStopsTheOldHolder() {
        MongoIndexPublisher oldHolder = (MongoIndexPublisher) publisher;
        MongoIndexPublisher newHolder = process(clock, VersionArtifacts.NONE);
        oldHolder.publish(books(1), TOKEN_1);

        newHolder.fence(TOKEN_2);

        StaleTokenException e = assertThrows(StaleTokenException.class, () -> oldHolder.publish(books(2), TOKEN_1));
        assertEquals(TOKEN_2.value(), e.newest());
        assertEquals(1, newHolder.current().version());
    }

    /**
     * Two processes publish at the same time with different tokens. Every version that exists is
     * one of the newer holder's or was published before its fence; the stale holder gets
     * StaleTokenException, never a version after the newer one's.
     */
    @Test
    void racingHoldersInTwoProcessesNeverInterleaveAfterTheFence() throws Exception {
        MongoIndexPublisher oldHolder = (MongoIndexPublisher) publisher;
        MongoIndexPublisher newHolder = process(clock, VersionArtifacts.NONE);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<List<Manifest>>> both = List.of(
                    () -> publishMany(oldHolder, 100, TOKEN_1),
                    () -> {
                        newHolder.fence(TOKEN_2);
                        return publishMany(newHolder, 200, TOKEN_2);
                    });
            List<Future<List<Manifest>>> results = pool.invokeAll(both, 60, TimeUnit.SECONDS);
            List<Manifest> fromNew = results.get(1).get();
            assertEquals(10, fromNew.size(), "the newer holder published all of its books");

            long firstOfNew = fromNew.get(0).version();
            Manifest last = newHolder.current();
            for (long v = 1; v <= last.version(); v++) {
                Manifest m = newHolder.manifest(v).orElseThrow();
                assertTrue(v < firstOfNew || m.token() == TOKEN_2.value(),
                        "version " + v + " was published by the stale holder after the fence");
                if (v > 1) {
                    assertTrue(m.books().containsAll(newHolder.manifest(v - 1).orElseThrow().books()));
                }
            }
            try {
                results.get(0).get();
            } catch (ExecutionException e) {
                assertInstanceOf(StaleTokenException.class, e.getCause());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static List<Manifest> publishMany(IndexPublisher publisher, int firstId, FencingToken token) {
        List<Manifest> published = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            published.add(publisher.publish(books(firstId + i), token));
        }
        return published;
    }

    // --- orphans ----------------------------------------------------------------------------

    /**
     * A holder that was fenced out after inserting the manifest of V+1 leaves an orphan. The new
     * holder must not retry V+1 forever: the orphan can never become current, so it is replaced.
     */
    @Test
    void anOrphanOfAFencedHolderDoesNotBlockTheNextVersion() {
        publisher.publish(books(1), TOKEN_1);
        orphan(2, books(1, 99), TOKEN_1);
        publisher.fence(TOKEN_2);

        Manifest v2 = publisher.publish(books(5), TOKEN_2);

        assertEquals(2, v2.version());
        assertEquals(new java.util.TreeSet<>(books(1, 5)), v2.books());
        assertEquals(v2, publisher.current());
    }

    /** An orphan of this same token is a publication of this node that crashed half-way. */
    @Test
    void anOldOrphanOfTheSameTokenIsACrashAndIsReplaced() {
        publisher.publish(books(1), TOKEN_1);
        orphan(2, books(1, 99), TOKEN_1);
        clock.advance(MongoIndexPublisher.ORPHAN_AFTER.plusSeconds(1));

        Manifest v2 = publisher.publish(books(5), TOKEN_1);

        assertEquals(new java.util.TreeSet<>(books(1, 5)), v2.books());
    }

    private void orphan(long version, Set<BookId> books, FencingToken token) {
        Manifest orphan = Manifest.published(version, books, token.value(), token.holder(), clock.instant(),
                Optional.empty());
        database().getCollection(MongoIndexPublisher.MANIFESTS)
                .insertOne(MongoIndexPublisher.ManifestDocuments.toDocument(orphan));
    }

    // --- outages ----------------------------------------------------------------------------

    @Nested
    class WithoutMongoDB {

        @Test
        void everyOperationIsStorageUnavailable() {
            try (MongoClient down = MongoClients.create(MongoClientSettings.builder()
                    .applyConnectionString(new ConnectionString("mongodb://localhost:1/?serverSelectionTimeoutMS=300"))
                    .build())) {
                MongoIndexPublisher unreachable = new MongoIndexPublisher(down.getDatabase("x"),
                        VersionArtifacts.NONE, clock);
                FencingToken token = new FencingToken(LeaseRole.PUBLISHER, NODE_1, 1);

                assertThrows(StorageUnavailableException.class, unreachable::current);
                assertThrows(StorageUnavailableException.class, () -> unreachable.fence(token));
                assertThrows(StorageUnavailableException.class, () -> unreachable.publish(books(1), token));
                assertThrows(StorageUnavailableException.class, () -> unreachable.manifest(1));
            }
        }
    }
}
