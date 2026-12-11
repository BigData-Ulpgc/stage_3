package es.ulpgc.bigdata.worker;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.client.config.ClientConnectionStrategyConfig.ReconnectMode;
import com.hazelcast.core.HazelcastInstance;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * The connections of one worker, opened the first time a role asks for them and shared by every
 * role: one MongoDB client and one Hazelcast client per process. Two Hazelcast clients would
 * also clash, because their instance name is the node id. Closed last, after every role.
 */
public final class Connections implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(Connections.class);

    private final NodeId node;
    private final WorkerSettings settings;
    private MongoClient mongo;
    private HazelcastInstance hazelcast;

    public Connections(NodeId node, WorkerSettings settings) {
        this.node = Objects.requireNonNull(node, "node");
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    public synchronized MongoDatabase mongo() {
        if (mongo == null) {
            mongo = MongoClients.create(MongoClientSettings.builder()
                    .applicationName("worker-" + node)
                    // before the URI, so that the URI can change it
                    .applyToClusterSettings(cluster -> cluster.serverSelectionTimeout(5, TimeUnit.SECONDS))
                    .applyConnectionString(new ConnectionString(settings.mongoUri())).build());
        }
        return mongo.getDatabase(settings.mongoDatabase());
    }

    /** Blocks until the cluster answers for the first time; then it reconnects by itself. */
    public synchronized HazelcastInstance hazelcast() {
        if (hazelcast == null) {
            LOG.info("connecting to Hazelcast cluster {} at {}", settings.hzClusterName(), settings.hzMembers());
            ClientConfig client = new ClientConfig().setClusterName(settings.hzClusterName())
                    .setInstanceName("worker-" + node);
            settings.hzMembers().forEach(client.getNetworkConfig()::addAddress);
            // Fail an operation at once while disconnected, and keep trying to reconnect forever.
            client.getConnectionStrategyConfig().setReconnectMode(ReconnectMode.ASYNC);
            hazelcast = HazelcastClient.newHazelcastClient(client);
        }
        return hazelcast;
    }

    @Override
    public synchronized void close() {
        if (hazelcast != null) {
            hazelcast.shutdown();
        }
        if (mongo != null) {
            mongo.close();
        }
    }
}
