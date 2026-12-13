package es.ulpgc.bigdata.worker.ingest;

import es.ulpgc.bigdata.adapters.coordinationhazelcast.HazelcastWorkCoordinator;
import es.ulpgc.bigdata.adapters.documentsmongo.MongoDocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.worker.BackgroundRole;
import es.ulpgc.bigdata.worker.Connections;
import es.ulpgc.bigdata.worker.CoordinationSettings;
import es.ulpgc.bigdata.worker.WorkerConfig;
import es.ulpgc.bigdata.worker.WorkerSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The role ingest wired as Main wires it, on a real MongoDB and Hazelcast (CI starts both, see
 * .github/scripts/start-test-services.sh): books seeded in the cluster end in the document store.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
@EnabledIfEnvironmentVariable(named = "HZ_MEMBERS", matches = ".+")
class IngestRoleTest {

    /** Far from the ids of the other tests that share the cluster. */
    private static final List<BookId> BOOKS = IntStream.rangeClosed(900_001, 900_005).mapToObj(BookId::new).toList();
    private static final BookId WITHOUT_MARKERS = new BookId(900_006);

    @TempDir
    Path books;

    @Test
    @Timeout(60)
    void seededBooksEndReadyInTheDocumentStore() throws Exception {
        for (BookId id : BOOKS) {
            write(id, "Title: Book " + id + "\n\n*** START OF THE PROJECT GUTENBERG EBOOK " + id + " ***\nbody\n"
                    + "*** END OF THE PROJECT GUTENBERG EBOOK " + id + " ***\n");
        }
        write(WITHOUT_MARKERS, "no markers at all");
        String database = "ingest_role_test_" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, String> env = new HashMap<>(System.getenv());
        env.putAll(Map.of("NODE_ID", "it-node", "WORKER_ROLES", "ingest", "DESIGN", "A", "ADVERTISE_HOST", "localhost",
                "MONGO_DATABASE", database, "HZ_CLUSTER_NAME", System.getenv().getOrDefault("HZ_CLUSTER_NAME",
                        "search-engine-test")));
        WorkerConfig config = WorkerConfig.fromEnv(env, () -> "it-node");
        CoordinationSettings coordination = CoordinationSettings.fromEnv(env);

        try (Connections connections = new Connections(config.nodeId(), WorkerSettings.fromEnv(env, "localhost"))) {
            HazelcastWorkCoordinator coordinator = new HazelcastWorkCoordinator(connections.hazelcast(),
                    Clock.systemUTC(), coordination.lease(), coordination.maxAttempts());
            List<BookId> all = new java.util.ArrayList<>(BOOKS);
            all.add(WITHOUT_MARKERS);
            coordinator.seed(all);

            try (BackgroundRole ingest = IngestRole.connect(config,
                    new IngestSettings(IngestSettings.Source.LOCAL, Optional.of(books), 2), coordination, connections)) {
                ingest.start();
                while (!BOOKS.stream().allMatch(id -> coordinator.state(id).equals(Optional.of(BookState.DOWNLOADED)))
                        || coordinator.state(WITHOUT_MARKERS).equals(Optional.of(BookState.PENDING))) {
                    Thread.sleep(50);
                }
            }

            assertEquals(Optional.of(BookState.FAILED), coordinator.state(WITHOUT_MARKERS));
            MongoDocumentStore store = new MongoDocumentStore(connections.mongo());
            assertTrue(BOOKS.stream().allMatch(id -> store.findReady(id).isPresent()));
            connections.mongo().drop();
        }
    }

    private void write(BookId id, String text) throws IOException {
        Files.writeString(books.resolve("pg" + id + ".txt"), text);
    }
}
