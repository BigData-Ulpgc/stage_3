package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertThrows;

/** Without MongoDB nobody holds a role: every call is an outage. Needs no server. */
class UnreachableLeaseStoreTest {

    private static final NodeId NODE = new NodeId("node-1");

    private final MongoClient client = MongoClients.create(MongoClientSettings.builder()
            .applyConnectionString(new ConnectionString("mongodb://127.0.0.1:" + closedPort()))
            .applyToClusterSettings(cluster -> cluster.serverSelectionTimeout(300, TimeUnit.MILLISECONDS))
            .build());
    private final MongoLeaderLease lease =
            new MongoLeaderLease(client.getDatabase("nowhere"), Clock.systemUTC(), Duration.ofSeconds(15));

    @AfterEach
    void close() {
        client.close();
    }

    @Test
    void acquiringIsAnOutageThoughCreatingItNeedsNoServer() {
        assertThrows(StorageUnavailableException.class, () -> lease.tryAcquire(LeaseRole.COORDINATOR, NODE));
    }

    @Test
    void renewingIsAnOutage() {
        assertThrows(StorageUnavailableException.class,
                () -> lease.renew(new FencingToken(LeaseRole.COORDINATOR, NODE, 1)));
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();                       // free, and nobody listens once closed
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
