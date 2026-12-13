package es.ulpgc.bigdata.worker;

import es.ulpgc.bigdata.adapters.coordinationhazelcast.HazelcastWorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.worker.coordinator.CoordinatorRole;
import es.ulpgc.bigdata.worker.coordinator.CoordinatorSettings;
import es.ulpgc.bigdata.worker.ingest.IngestRole;
import es.ulpgc.bigdata.worker.ingest.IngestSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Two workers as Main wires them, on a real MongoDB and Hazelcast: one with the role coordinator
 * seeds the books, the other with the role ingest downloads them. Nobody seeds by hand.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
@EnabledIfEnvironmentVariable(named = "HZ_MEMBERS", matches = ".+")
class ClusterPipelineTest {

    /** Far from the ids of the other tests that share the cluster. */
    private static final String SEED = "900201-900205";

    @TempDir
    Path books;

    @Test
    @Timeout(60)
    void theCoordinatorSeedsAndTheIngestWorkerDownloads() throws Exception {
        List<BookId> seeded = CoordinatorSettings.fromEnv(Map.of("SEED_BOOKS", SEED)).seed();
        for (BookId id : seeded) {
            Files.writeString(books.resolve("pg" + id + ".txt"), "Title: Book " + id
                    + "\n\n*** START OF THE PROJECT GUTENBERG EBOOK " + id + " ***\nbody\n"
                    + "*** END OF THE PROJECT GUTENBERG EBOOK " + id + " ***\n");
        }
        String database = "cluster_pipeline_test_" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, String> coordinatorEnv = env("coordinator-node", "coordinator", database);
        Map<String, String> ingestEnv = env("ingest-node", "ingest", database);

        try (Connections coordinatorNode = connect(coordinatorEnv); Connections ingestNode = connect(ingestEnv)) {
            CoordinationSettings coordination = CoordinationSettings.fromEnv(coordinatorEnv);
            HazelcastWorkCoordinator states = new HazelcastWorkCoordinator(ingestNode.hazelcast(), Clock.systemUTC(),
                    coordination.lease(), coordination.maxAttempts());
            try (BackgroundRole coordinator = CoordinatorRole.connect(config(coordinatorEnv),
                         CoordinatorSettings.fromEnv(coordinatorEnv), coordination, coordinatorNode);
                 BackgroundRole ingest = IngestRole.connect(config(ingestEnv),
                         new IngestSettings(IngestSettings.Source.LOCAL, Optional.of(books), 2), coordination, ingestNode)) {
                coordinator.start();
                ingest.start();
                while (!seeded.stream().allMatch(id -> states.state(id).equals(Optional.of(BookState.DOWNLOADED)))) {
                    Thread.sleep(50);
                }
            }
            coordinatorNode.mongo().drop();
        }
    }

    private static Map<String, String> env(String node, String roles, String database) {
        Map<String, String> env = new HashMap<>(System.getenv());
        env.putAll(Map.of("NODE_ID", node, "WORKER_ROLES", roles, "DESIGN", "A", "ADVERTISE_HOST", "localhost",
                "MONGO_DATABASE", database, "SEED_BOOKS", SEED, "LEADER_LEASE_SECONDS", "3",
                "HZ_CLUSTER_NAME", System.getenv().getOrDefault("HZ_CLUSTER_NAME", "search-engine-test")));
        return env;
    }

    private static WorkerConfig config(Map<String, String> env) {
        return WorkerConfig.fromEnv(env, () -> env.get("NODE_ID"));
    }

    private static Connections connect(Map<String, String> env) {
        return new Connections(config(env).nodeId(), WorkerSettings.fromEnv(env, "localhost"));
    }
}
