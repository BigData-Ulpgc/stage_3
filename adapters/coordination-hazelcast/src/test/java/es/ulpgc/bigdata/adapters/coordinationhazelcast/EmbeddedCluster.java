package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Real Hazelcast members in this JVM, joined by TCP on localhost, with one backup of each entry. */
final class EmbeddedCluster implements AutoCloseable {

    private static final int FIRST_PORT = 5951;

    private final String name = "coordination-test-" + UUID.randomUUID();
    private final List<HazelcastInstance> members = new ArrayList<>();

    EmbeddedCluster(int size) {
        for (int i = 0; i < size; i++) {
            members.add(Hazelcast.newHazelcastInstance(config()));
        }
    }

    HazelcastInstance member(int i) {
        return members.get(i);
    }

    private Config config() {
        Config config = new Config().setClusterName(name);
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.setProperty("hazelcast.logging.type", "none");
        config.getJetConfig().setEnabled(false);
        config.getNetworkConfig().setPort(FIRST_PORT).setPortAutoIncrement(true).setPortCount(20);
        config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        JoinConfig join = config.getNetworkConfig().getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true);
        for (int port = FIRST_PORT; port < FIRST_PORT + 5; port++) {
            join.getTcpIpConfig().addMember("127.0.0.1:" + port);
        }
        return config;
    }

    @Override
    public void close() {
        members.forEach(member -> member.getLifecycleService().terminate());
    }
}
