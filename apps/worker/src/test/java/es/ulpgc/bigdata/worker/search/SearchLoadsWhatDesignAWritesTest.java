package es.ulpgc.bigdata.worker.search;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.adapters.indexlocal.GridFsVersionArtifacts;
import es.ulpgc.bigdata.adapters.indexlocal.MongoIndexPublisher;
import es.ulpgc.bigdata.adapters.indexlocal.MongoSegmentWriter;
import es.ulpgc.bigdata.adapters.searchlocal.GridFsArtifactStore;
import es.ulpgc.bigdata.adapters.searchlocal.LocalIndexReader;
import es.ulpgc.bigdata.adapters.searchlocal.MongoManifests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * DR-08's acceptance test (plan §6): what design A's writer (index-local) stores is what a search
 * worker (search-local, DP-04) downloads, verifies and serves, with nothing copied by hand. The two
 * adapters cannot see each other; only docs/index-formats.md joins them.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class SearchLoadsWhatDesignAWritesTest {

    private static final FencingToken TOKEN = new FencingToken(LeaseRole.PUBLISHER, new NodeId("lab-pc08"), 1);

    private static final IndexedBook FRANKENSTEIN = new IndexedBook(new BookMetadata(new BookId(84),
            "Frankenstein", "Mary Shelley", "en", 1993, YearSource.RELEASE_DATE, "October 1, 1993"),
            Set.of("monster", "creature"));
    private static final IndexedBook MOBY_DICK = new IndexedBook(new BookMetadata(new BookId(2701),
            "Moby Dick", null, "en", null, null, null), Set.of("whale", "sea", "monster"));
    private static final IndexedBook DRACULA = new IndexedBook(new BookMetadata(new BookId(345),
            "Dracula", "Bram Stoker", "en", 1897, YearSource.ORIGINAL_PUBLICATION, null), Set.of("monster", "night"));

    private MongoClient client;
    private MongoDatabase database;

    @BeforeEach
    void connect() {
        client = MongoClients.create(System.getenv("MONGO_URI"));
        database = client.getDatabase("design_a_test_" + UUID.randomUUID().toString().substring(0, 8));
    }

    @AfterEach
    void drop() {
        database.drop();
        client.close();
    }

    @Test
    void aSearchWorkerStartedOnAnotherMachineServesThePublishedVersion(@TempDir Path pc03, @TempDir Path pc05) {
        // Two indexers write; the holder of the PUBLISHER lease publishes.
        new MongoSegmentWriter(database).add(IndexBatch.of(FRANKENSTEIN));
        new MongoSegmentWriter(database).add(IndexBatch.of(MOBY_DICK, DRACULA));
        MongoIndexPublisher publisher = new MongoIndexPublisher(database, new GridFsVersionArtifacts(database),
                Clock.systemUTC());
        publisher.fence(TOKEN);
        Manifest v1 = publisher.publish(Set.of(FRANKENSTEIN.id(), MOBY_DICK.id()), TOKEN);

        // Two search workers, each with its own INDEX_DIR, follow CURRENT.
        LocalIndexReader first = searchWorker(pc03);
        LocalIndexReader second = searchWorker(pc05);

        IndexSnapshot snapshot = IndexSnapshot.of(v1);
        assertEquals(java.util.Optional.of(snapshot), first.current());
        assertEquals(second.current(), first.current(), "both serve the same version, same digest");
        assertEquals(Map.of("monster", ids(84, 2701), "night", List.of()),
                first.postings(snapshot, Set.of("monster", "night")), "Dracula was written but not published");
        assertEquals(Map.of(FRANKENSTEIN.id(), FRANKENSTEIN.metadata(), MOBY_DICK.id(), MOBY_DICK.metadata()),
                second.books(snapshot));
    }

    @Test
    void theNextVersionAddsBooksAndKeepsTheOldOnes(@TempDir Path pc03) {
        MongoSegmentWriter writer = new MongoSegmentWriter(database);
        MongoIndexPublisher publisher = new MongoIndexPublisher(database, new GridFsVersionArtifacts(database),
                Clock.systemUTC());
        publisher.fence(TOKEN);
        writer.add(IndexBatch.of(FRANKENSTEIN, MOBY_DICK));
        publisher.publish(Set.of(FRANKENSTEIN.id(), MOBY_DICK.id()), TOKEN);
        LocalIndexReader search = searchWorker(pc03);

        writer.add(IndexBatch.of(DRACULA));
        Manifest v2 = publisher.publish(Set.of(DRACULA.id()), TOKEN);
        search.load(new MongoManifests(database).get());

        IndexSnapshot snapshot = IndexSnapshot.of(v2);
        assertEquals(2, snapshot.version());
        assertEquals(3, snapshot.bookCount());
        assertEquals(Map.of("monster", ids(84, 345, 2701), "night", ids(345)),
                search.postings(snapshot, Set.of("monster", "night")));
    }

    private LocalIndexReader searchWorker(Path indexDir) {
        LocalIndexReader reader = new LocalIndexReader(new GridFsArtifactStore(database), indexDir);
        reader.load(new MongoManifests(database).get());
        return reader;
    }

    private static List<BookId> ids(int... ids) {
        return java.util.Arrays.stream(ids).mapToObj(BookId::new).toList();
    }
}
