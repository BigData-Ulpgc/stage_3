package es.ulpgc.bigdata.worker.search;

import com.hazelcast.config.Config;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import es.ulpgc.bigdata.adapters.indexhazelcast.HazelcastIndexWriter;
import es.ulpgc.bigdata.adapters.searchhazelcast.HazelcastIndexReader;
import es.ulpgc.bigdata.adapters.searchlocal.LocalIndexReader;
import es.ulpgc.bigdata.core.application.search.SearchBooks;
import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "Hecho cuando" of DP-05: the same index gives the same answers in A and in B. Design B is written
 * by its real writer (index-hazelcast, DR-09), so this also checks that the reader reads what it writes.
 */
class DesignsGiveTheSameAnswersTest {

    @TempDir
    static Path dir;
    static HazelcastInstance one;
    static HazelcastInstance two;
    static SearchBooks designA;
    static SearchBooks designB;

    @BeforeAll
    static void loadTheSameVersion() {
        List<IndexedBook> written = DemoIndex.books(330);
        List<IndexedBook> published = written.subList(0, 300);
        byte[] bytes = DemoIndex.artifact(1, published);
        Manifest manifest = DemoIndex.manifest(1, published, new IndexArtifact("x", Digests.sha256(bytes), bytes.length));

        LocalIndexReader a = new LocalIndexReader(artifact -> new ByteArrayInputStream(bytes), dir);
        a.load(manifest);
        designA = new SearchBooks(a, new QueryTerms());

        one = Hazelcast.newHazelcastInstance(config());
        two = Hazelcast.newHazelcastInstance(config());
        assertEquals(2, one.getCluster().getMembers().size());
        // Design B's real writer (DR-09), in batches of 25 as the indexers do; 30 books more than the published ones.
        HazelcastIndexWriter writer = new HazelcastIndexWriter(one, Duration.ofSeconds(30));
        for (int from = 0; from < written.size(); from += 25) {
            writer.add(new IndexBatch(written.subList(from, Math.min(from + 25, written.size()))));
        }
        HazelcastIndexReader b = new HazelcastIndexReader(two, HazelcastIndexReader.Mode.EXECUTOR,
                Duration.ofSeconds(10), trace -> { });
        b.load(manifest);
        designB = new SearchBooks(b, new QueryTerms());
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
