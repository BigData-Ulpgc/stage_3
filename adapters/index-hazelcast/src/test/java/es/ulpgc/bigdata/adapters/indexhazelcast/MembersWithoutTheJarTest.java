package es.ulpgc.bigdata.adapters.indexhazelcast;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.core.HazelcastInstance;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The member the CI starts (start-test-services.sh) is a stock image without this module's jar: a
 * mistake of the deployment must say so, and not look like an outage that a retry would fix.
 */
@EnabledIfEnvironmentVariable(named = "HZ_MEMBERS", matches = ".+")
class MembersWithoutTheJarTest {

    @Test
    void writingSaysWhatToMount() {
        ClientConfig config = new ClientConfig()
                .setClusterName(System.getenv().getOrDefault("HZ_CLUSTER_NAME", "search-engine-test"));
        for (String member : System.getenv("HZ_MEMBERS").split(",")) {
            config.getNetworkConfig().addAddress(member.trim());
        }
        config.setProperty("hazelcast.logging.type", "none");
        config.getConnectionStrategyConfig().getConnectionRetryConfig().setClusterConnectTimeoutMillis(10_000);
        HazelcastInstance client = HazelcastClient.newHazelcastClient(config);
        try {
            HazelcastIndexWriter writer = new HazelcastIndexWriter(client, Duration.ofSeconds(20));
            IndexedBook book = new IndexedBook(new BookMetadata(new BookId(1), "t", null, null, null, null, null),
                    Set.of("whale"));

            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> writer.add(IndexBatch.of(book)));

            assertTrue(e.getMessage().contains("adapter-index-hazelcast.jar"), e.getMessage());
        } finally {
            client.shutdown();
        }
    }
}
