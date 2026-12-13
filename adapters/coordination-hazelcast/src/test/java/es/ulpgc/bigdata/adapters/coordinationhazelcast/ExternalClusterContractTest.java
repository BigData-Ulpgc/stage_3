package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.core.HazelcastInstance;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The contract through a client, on members of the official image, which do not have our classes
 * (as in the lab): proves that they compare and query BookTask by its Compact fields. Skipped
 * without HZ_MEMBERS (CI sets it, see .github/scripts/start-test-services.sh).
 */
@EnabledIfEnvironmentVariable(named = "HZ_MEMBERS", matches = ".+")
class ExternalClusterContractTest extends HazelcastCoordinatorContract {

    private static HazelcastInstance client;

    @BeforeAll
    static void connect() {
        ClientConfig config = new ClientConfig()
                .setClusterName(System.getenv().getOrDefault("HZ_CLUSTER_NAME", "search-engine-test"));
        config.setProperty("hazelcast.logging.type", "none");
        config.getNetworkConfig().addAddress(System.getenv("HZ_MEMBERS").split(","));
        client = HazelcastClient.newHazelcastClient(config);
    }

    @AfterAll
    static void disconnect() {
        client.shutdown();
    }

    @Override
    protected HazelcastInstance hazelcast() {
        return client;
    }
}
