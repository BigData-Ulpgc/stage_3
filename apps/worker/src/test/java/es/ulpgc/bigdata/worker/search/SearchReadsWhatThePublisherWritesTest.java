package es.ulpgc.bigdata.worker.search;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.adapters.indexlocal.MongoIndexPublisher;
import es.ulpgc.bigdata.adapters.indexlocal.VersionArtifacts;
import es.ulpgc.bigdata.adapters.searchlocal.MongoManifests;
import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The publisher (index-local, DR-07) and the reader of the search workers (search-local's
 * MongoManifests, DP-07) are two adapters that cannot see each other: this checks that what one
 * writes is exactly what the other reads, in both designs.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class SearchReadsWhatThePublisherWritesTest {

    private static final FencingToken TOKEN = new FencingToken(LeaseRole.PUBLISHER, new NodeId("lab-pc08"), 3);
    /** MongoDB keeps milliseconds: so does this clock, so the read manifest equals the written one. */
    private final Clock clock = Clock.fixed(Instant.now().truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);

    private MongoClient client;
    private MongoDatabase database;

    @BeforeEach
    void connect() {
        client = MongoClients.create(System.getenv("MONGO_URI"));
        database = client.getDatabase("handoff_test_" + UUID.randomUUID().toString().substring(0, 8));
    }

    @AfterEach
    void drop() {
        database.drop();
        client.close();
    }

    @Test
    void beforeAnyPublicationBothSeeVersionZero() {
        MongoIndexPublisher publisher = new MongoIndexPublisher(database, VersionArtifacts.NONE, clock);
        publisher.fence(TOKEN);                       // creates CURRENT at version 0

        assertSame(Manifest.EMPTY, new MongoManifests(database).get());
        assertEquals(Manifest.EMPTY, publisher.current());
    }

    @Test
    void designBManifestsAreReadAsWritten() {
        MongoIndexPublisher publisher = new MongoIndexPublisher(database, VersionArtifacts.NONE, clock);
        MongoManifests search = new MongoManifests(database);

        Manifest v1 = publisher.publish(ids(2, 1), TOKEN);
        assertEquals(v1, search.get());

        Manifest v2 = publisher.publish(ids(7), TOKEN);
        assertEquals(v2, search.get(), "search follows CURRENT to the new version");
        assertEquals(Manifest.digestOf(ids(1, 2, 7)), search.get().booksDigest());
    }

    @Test
    void designAManifestsCarryTheArtifactSearchDownloads() {
        ObjectId file = new ObjectId();
        IndexArtifact artifact = new IndexArtifact(file.toHexString(), Digests.sha256("artifact bytes"), 14);
        MongoIndexPublisher publisher = new MongoIndexPublisher(database,
                (version, books) -> Optional.of(artifact), clock);

        Manifest v1 = publisher.publish(ids(84, 2701), TOKEN);
        Manifest read = new MongoManifests(database).get();

        assertEquals(v1, read);
        assertEquals(Optional.of(artifact), read.artifact());
    }

    private static Set<BookId> ids(int... ids) {
        return java.util.Arrays.stream(ids).mapToObj(BookId::new).collect(java.util.stream.Collectors.toSet());
    }
}
