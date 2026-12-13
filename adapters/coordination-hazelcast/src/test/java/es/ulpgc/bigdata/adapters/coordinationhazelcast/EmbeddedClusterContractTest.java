package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.core.HazelcastInstance;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

/** The contract on two members in this JVM: runs everywhere, no server needed. */
class EmbeddedClusterContractTest extends HazelcastCoordinatorContract {

    private static EmbeddedCluster cluster;

    @BeforeAll
    static void start() {
        cluster = new EmbeddedCluster(2);
    }

    @AfterAll
    static void stop() {
        cluster.close();
    }

    @Override
    protected HazelcastInstance hazelcast() {
        return cluster.member(1);
    }
}
