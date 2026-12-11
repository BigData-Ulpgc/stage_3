package es.ulpgc.bigdata.worker.search;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.adapters.indexhazelcast.HazelcastIndexWriter;
import es.ulpgc.bigdata.adapters.indexlocal.GridFsVersionArtifacts;
import es.ulpgc.bigdata.adapters.indexlocal.MongoIndexPublisher;
import es.ulpgc.bigdata.adapters.indexlocal.MongoSegmentWriter;
import es.ulpgc.bigdata.adapters.searchhazelcast.HazelcastIndexReader;
import es.ulpgc.bigdata.adapters.searchlocal.GridFsArtifactStore;
import es.ulpgc.bigdata.adapters.searchlocal.LocalIndexReader;
import es.ulpgc.bigdata.adapters.searchlocal.MongoManifests;
import es.ulpgc.bigdata.core.application.search.SearchBooks;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "Hecho cuando" of DP-05: the same index gives the same answers in A and in B. Both designs are
 * written by their real writers (index-local, DR-08, and index-hazelcast, DR-09), in batches, and the
 * version both serve is the manifest the real publisher (DR-07) stored: so this also checks that each
 * reader reads what its writer writes.
 */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class DesignsGiveTheSameAnswersTest {

    private static final int BATCH = 25;

    @TempDir
    static Path dir;
    static MongoClient mongo;
    static MongoDatabase database;
    static HazelcastInstance one;
    static HazelcastInstance two;
    static SearchBooks designA;
    static SearchBooks designB;

    @BeforeAll
    static void loadTheSameVersion() {
        List<IndexedBook> written = DemoIndex.books(330);           // 30 books more than the published ones
        List<IndexedBook> published = written.subList(0, 300);

        one = Hazelcast.newHazelcastInstance(config());
        two = Hazelcast.newHazelcastInstance(config());
        assertEquals(2, one.getCluster().getMembers().size());
        mongo = MongoClients.create(System.getenv("MONGO_URI"));
        database = mongo.getDatabase("equivalence_" + dir.getFileName().toString().replaceAll("[^A-Za-z0-9]", ""));

        // The indexers: every batch goes to both designs' writers.
        MongoSegmentWriter writerA = new MongoSegmentWriter(database);
        HazelcastIndexWriter writerB = new HazelcastIndexWriter(one, Duration.ofSeconds(30));
        for (int from = 0; from < written.size(); from += BATCH) {
            IndexBatch batch = new IndexBatch(written.subList(from, Math.min(from + BATCH, written.size())));
            writerA.add(batch);
            writerB.add(batch);
        }

        // The publisher: version 1, with design A's artifact.
        FencingToken token = new FencingToken(LeaseRole.PUBLISHER, new NodeId("equivalence"), 1);
        MongoIndexPublisher publisher = new MongoIndexPublisher(database, new GridFsVersionArtifacts(database),
                Clock.systemUTC());
        publisher.fence(token);
        publisher.publish(published.stream().map(IndexedBook::id).collect(java.util.stream.Collectors.toSet()), token);
        Manifest manifest = new MongoManifests(database).get();
        assertEquals(300, manifest.books().size());

        LocalIndexReader a = new LocalIndexReader(new GridFsArtifactStore(database), dir);
        a.load(manifest);
        designA = new SearchBooks(a, SearchParts.queryTokenizer());

        HazelcastIndexReader b = new HazelcastIndexReader(two, HazelcastIndexReader.Mode.EXECUTOR,
                Duration.ofSeconds(10), trace -> { });
        b.load(manifest);
        designB = new SearchBooks(b, SearchParts.queryTokenizer());
    }

    static Config config() {
        Config config = new Config().setClusterName("equivalence-" + dir.getFileName());
        config.setProperty("hazelcast.phone.home.enabled", "false").setProperty("hazelcast.logging.type", "none");
        config.getNetworkConfig().setPort(5951).getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        config.getNetworkConfig().getJoin().getAutoDetectionConfig().setEnabled(false);
        config.getNetworkConfig().getJoin().getTcpIpConfig().setEnabled(true).addMember("127.0.0.1:5951")
                .addMember("127.0.0.1:5952");
        return config;
    }

    @AfterAll
    static void stop() {
        one.getLifecycleService().terminate();
        two.getLifecycleService().terminate();
        database.drop();
        mongo.close();
    }

    @Test
    void everyQueryGivesTheSameAnswer() {
        Random random = new Random(7);
        String[] common = {"whale", "river", "sea", "monster", "captain", "nothing"};
        int withResults = 0;
        for (int i = 0; i < 500; i++) {
            Map<String, List<String>> params = new HashMap<>();
            params.put("q", List.of(common[random.nextInt(common.length)] + (random.nextBoolean() ? ""
                    : " the word" + random.nextInt(60))));
            if (random.nextInt(3) == 0) {
                params.put("language", List.of(random.nextBoolean() ? "en" : "fr"));
            }
            if (random.nextInt(4) == 0) {
                params.put("author", List.of("author " + random.nextInt(9)));
            }
            if (random.nextInt(5) == 0) {
                params.put("year", List.of("" + (1990 + random.nextInt(30))));
            }
            params.put("offset", List.of("" + random.nextInt(8)));
            params.put("limit", List.of("" + (1 + random.nextInt(50))));

            SearchBooks.SearchResult a = designA.search(params);
            assertEquals(a, designB.search(params), params.toString());
            withResults += a.total() > 0 ? 1 : 0;
        }
        assertTrue(withResults > 100, "the test would prove nothing: only " + withResults + " queries found books");
    }

    @Test
    void theWriterAndTheReaderOfDesignBUseTheSameMaps() {
        assertEquals(HazelcastIndexReader.POSTINGS, HazelcastIndexWriter.POSTINGS);
        assertEquals(HazelcastIndexReader.BOOKS, HazelcastIndexWriter.BOOKS);
    }

    @Test
    void theFiltersAndTheBooksAreTheSame() {
        assertEquals(300, designA.filters().books());
        assertEquals(designA.filters(), designB.filters());
        for (int id = 3; id <= 900; id += 3) {
            assertEquals(designA.book("" + id), designB.book("" + id));
        }
    }
}
