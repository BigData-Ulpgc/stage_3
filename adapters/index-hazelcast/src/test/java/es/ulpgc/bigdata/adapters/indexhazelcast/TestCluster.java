package es.ulpgc.bigdata.adapters.indexhazelcast;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Real Hazelcast members in this JVM, on 127.0.0.1 only, and clients like the workers'. */
final class TestCluster implements AutoCloseable {

    final String name = "index-test-" + UUID.randomUUID();
    final List<HazelcastInstance> members = new ArrayList<>();
    private final List<HazelcastInstance> clients = new ArrayList<>();

    TestCluster(int size) {
        for (int i = 0; i < size; i++) {
            members.add(Hazelcast.newHazelcastInstance(config()));
        }
    }

    private Config config() {
        Config config = new Config().setClusterName(name);
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.setProperty("hazelcast.logging.type", "none");
        config.getJetConfig().setEnabled(false);
        config.getNetworkConfig().setPort(5971).setPortAutoIncrement(true).setPortCount(20);
        config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        JoinConfig join = config.getNetworkConfig().getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true);
        for (int port = 5971; port < 5976; port++) {
            join.getTcpIpConfig().addMember("127.0.0.1:" + port);
        }
        config.addMapConfig(new MapConfig("*").setBackupCount(1));   // what the deployment needs
        return config;
    }

    HazelcastInstance member(int i) {
        return members.get(i);
    }

    /** A client connected to every member, as a worker is. */
    HazelcastInstance client() {
        ClientConfig config = new ClientConfig().setClusterName(name);
        members.forEach(m -> config.getNetworkConfig().addAddress("127.0.0.1:"
                + m.getCluster().getLocalMember().getAddress().getPort()));
        config.setProperty("hazelcast.logging.type", "none");
        HazelcastInstance client = HazelcastClient.newHazelcastClient(config);
        clients.add(client);
        return client;
    }

    /**
     * Waits until every backup is in sync (no migrations): only then can a member die without losing
     * data with one backup. A cluster that has just formed is still moving partitions for a while.
     */
    void awaitSafe() {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        while (!member(0).getPartitionService().isClusterSafe()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("the cluster did not become safe in 30 s");
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    void clear() {
        member(0).getMap(HazelcastIndexWriter.POSTINGS).clear();
        member(0).getMap(HazelcastIndexWriter.BOOKS).clear();
    }

    @Override
    public void close() {
        clients.forEach(HazelcastInstance::shutdown);
        members.forEach(m -> m.getLifecycleService().terminate());
    }
}
