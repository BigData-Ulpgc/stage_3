package es.ulpgc.bigdata.worker.index;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.adapters.coordinationhazelcast.HazelcastWorkCoordinator;
import es.ulpgc.bigdata.adapters.coordinationhazelcast.MongoLeaderLease;
import es.ulpgc.bigdata.adapters.documentsmongo.MongoDocumentStore;
import es.ulpgc.bigdata.adapters.indexhazelcast.HazelcastIndexWriter;
import es.ulpgc.bigdata.adapters.indexlocal.GridFsVersionArtifacts;
import es.ulpgc.bigdata.adapters.indexlocal.MongoIndexPublisher;
import es.ulpgc.bigdata.adapters.indexlocal.MongoSegmentWriter;
import es.ulpgc.bigdata.adapters.indexlocal.VersionArtifacts;
import es.ulpgc.bigdata.adapters.searchhazelcast.HazelcastIndexReader;
import es.ulpgc.bigdata.adapters.searchlocal.GridFsArtifactStore;
import es.ulpgc.bigdata.adapters.searchlocal.LocalIndexReader;
import es.ulpgc.bigdata.adapters.searchlocal.MongoManifests;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.application.port.IndexWriter;

import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.application.publish.PublishVersion;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.RawBook;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.Stage;
import es.ulpgc.bigdata.worker.Design;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The index role of two workers, on a real MongoDB and a real Hazelcast member, in both designs:
 * books that are ingested end up published and searchable, one worker publishes at a time, and
 * when it stops the other one takes over (plan §6, DR-06 "with real adapters on one node").
 * The ingestion role is not mounted yet (CF-05): this test plays it through the coordinator.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class IndexRoleEndToEndTest {

    private static final Clock CLOCK = Clock.systemUTC();
    private static final NodeId INGESTER = new NodeId("ingest-test");
    private static final IndexSettings SETTINGS = new IndexSettings(2, 4, Duration.ofMillis(200),
            Duration.ofSeconds(30), Duration.ofSeconds(120), 3, Duration.ofSeconds(15), Duration.ofMillis(200));

    @TempDir
    Path indexDir;

    private final List<AutoCloseable> resources = new ArrayList<>();
    private HazelcastInstance hazelcast;
    private MongoDatabase database;
    private WorkCoordinator coordinator;
    private MongoDocumentStore store;

    private void startStores() {
        Config config = new Config().setClusterName("index-role-" + UUID.randomUUID());
        config.setProperty("hazelcast.phone.home.enabled", "false").setProperty("hazelcast.logging.type", "none");
        config.getJetConfig().setEnabled(false);
        config.getNetworkConfig().setPort(5981).setPortAutoIncrement(true).getInterfaces().setEnabled(true)
                .addInterface("127.0.0.1");
        config.getNetworkConfig().getJoin().getAutoDetectionConfig().setEnabled(false);
        config.getNetworkConfig().getJoin().getMulticastConfig().setEnabled(false);
        hazelcast = Hazelcast.newHazelcastInstance(config);
        resources.add(() -> hazelcast.getLifecycleService().terminate());

        MongoClient mongo = MongoClients.create(System.getenv("MONGO_URI"));
        database = mongo.getDatabase("index_role_" + UUID.randomUUID().toString().substring(0, 8));
        resources.add(mongo::close);
        resources.add(() -> database.drop());

        coordinator = new HazelcastWorkCoordinator(hazelcast, CLOCK, SETTINGS.taskLease(), SETTINGS.maxAttempts());
        store = new MongoDocumentStore(database);
    }

    @AfterEach
    void stop() throws Exception {
        for (int i = resources.size() - 1; i >= 0; i--) {
            resources.get(i).close();
        }
    }

    /** A worker with the index role, as IndexRole.connect builds it, on the test's stores. */
    private IndexRole indexWorker(String name, Design design) {
        NodeId node = new NodeId(name);
        IndexWriter writer = design == Design.A ? new MongoSegmentWriter(database)
                : new HazelcastIndexWriter(hazelcast, SETTINGS.writeTimeout());
        VersionArtifacts artifacts = design == Design.A ? new GridFsVersionArtifacts(database) : VersionArtifacts.NONE;
        MongoLeaderLease lease = new MongoLeaderLease(database, CLOCK, SETTINGS.leaderLease());
        PublishVersion publisher = new PublishVersion(lease, new MongoIndexPublisher(database, artifacts, CLOCK),
                coordinator, node);
        IndexRole role = new IndexRole(node, coordinator, store, writer, lease, publisher, SETTINGS);
        resources.add(role);
        role.start();
        return role;
    }

    /** What the ingestion role does (CF-05): store the book READY, then move it to the index queue. */
    private void ingest(List<RawBook> books) throws InterruptedException {
        books.forEach(book -> {
            store.save(StoredBook.of(book, INGESTER, Instant.now()));
            store.markReady(book.id());
        });
        coordinator.seed(books.stream().map(RawBook::id).toList());
        int done = 0;
        while (done < books.size()) {
            Optional<Claim> claim = coordinator.claim(Stage.INGESTION, INGESTER, Duration.ofSeconds(5));
            assertTrue(claim.isPresent(), "the seeded books are in the ingest queue");
            coordinator.complete(claim.get());
            done++;
        }
    }

    private static RawBook book(int id) {
        String header = "Title: Book number " + id + "\nAuthor: Author " + (id % 3) + "\nRelease date: May 1, "
                + (1990 + id) + " [eBook #" + id + "]\nLanguage: English\n";
        String body = "The whale and the sea. Chapter one of book" + Integer.toString(id, 36)
                + "marker, where the captain " + (id % 2 == 0 ? "sails at night." : "stays in port.");
        return new RawBook(new BookId(id), header, body);
    }

    private static Set<BookId> ids(IntStream ids) {
        return ids.mapToObj(BookId::new).collect(Collectors.toSet());
    }

    private void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "timed out waiting until " + what);
            Thread.sleep(100);
        }
    }

    private boolean allIn(Set<BookId> books, BookState state) {
        return books.stream().allMatch(id -> coordinator.state(id).orElse(null) == state);
    }

    @ParameterizedTest
    @EnumSource(Design.class)
    void twoIndexWorkersPublishWhatIsIngestedAndHandOverThePublisher(Design design) throws Exception {
        startStores();
        IndexRole first = indexWorker("lab-pc01", design);
        IndexRole second = indexWorker("lab-pc02", design);

        // 15 books, plus one whose body has only stopwords.
        List<RawBook> books = new ArrayList<>(IntStream.rangeClosed(1, 15).mapToObj(IndexRoleEndToEndTest::book).toList());
        books.add(new RawBook(new BookId(99), "Title: Empty\nLanguage: English\n", "the and of a"));
        ingest(books);

        Set<BookId> good = ids(IntStream.rangeClosed(1, 15));
        await("the 15 books are PUBLISHED", () -> allIn(good, BookState.PUBLISHED));
        await("the empty book FAILED", () -> allIn(Set.of(new BookId(99)), BookState.FAILED));

        Manifest manifest = new MongoManifests(database).get();
        assertEquals(good, manifest.books(), "exactly the good books are visible");
        assertEquals(design == Design.A, manifest.artifact().isPresent());
        assertEquals(1, (first.publisherToken().isPresent() ? 1 : 0) + (second.publisherToken().isPresent() ? 1 : 0),
                "one worker holds the PUBLISHER lease");

        // A search worker loads the version and finds the books by their body, not their header.
        IndexSnapshot snapshot = IndexSnapshot.of(manifest);
        IndexReader reader = searchWorker(design, manifest);
        Map<String, List<BookId>> found = reader.postings(snapshot,
                Set.of("whale", "night", "book7marker", "number"));
        assertEquals(List.copyOf(new java.util.TreeSet<>(good)), found.get("whale"));
        assertEquals(List.of(new BookId(7)), found.get("book7marker"));
        assertEquals(IntStream.rangeClosed(1, 15).filter(i -> i % 2 == 0).mapToObj(BookId::new).toList(),
                found.get("night"));
        assertEquals(List.of(), found.get("number"), "header words are not searchable");
        assertEquals("Book number 7", reader.books(snapshot).get(new BookId(7)).title());

        // The publisher stops: the other worker takes the lease with a newer token and goes on.
        IndexRole holder = first.publisherToken().isPresent() ? first : second;
        IndexRole other = holder == first ? second : first;
        long oldToken = holder.publisherToken().orElseThrow().value();
        holder.close();
        ingest(List.of(book(16), book(17)));

        Set<BookId> later = ids(IntStream.rangeClosed(16, 17));
        await("books 16 and 17 are PUBLISHED", () -> allIn(later, BookState.PUBLISHED));
        Manifest next = new MongoManifests(database).get();
        assertEquals(ids(IntStream.rangeClosed(1, 17)), next.books());
        assertTrue(next.version() > manifest.version());
        assertTrue(next.token() > oldToken, "published with a newer token: " + next.token() + " after " + oldToken);
        assertTrue(other.publisherToken().isPresent());
    }

    private IndexReader searchWorker(Design design, Manifest manifest) {
        if (design == Design.A) {
            LocalIndexReader reader = new LocalIndexReader(new GridFsArtifactStore(database), indexDir);
            reader.load(manifest);
            return reader;
        }
        HazelcastIndexReader reader = new HazelcastIndexReader(hazelcast, HazelcastIndexReader.Mode.EXECUTOR,
                Duration.ofSeconds(10), trace -> { });
        resources.add(reader);
        reader.load(manifest);
        return reader;
    }
}
