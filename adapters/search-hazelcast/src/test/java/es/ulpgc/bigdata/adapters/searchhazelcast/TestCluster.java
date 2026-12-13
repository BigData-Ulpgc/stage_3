package es.ulpgc.bigdata.adapters.searchhazelcast;

import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/** Real Hazelcast members in this JVM, joined by TCP on localhost. */
final class TestCluster implements AutoCloseable {

    final String name = "test-" + UUID.randomUUID();
    final List<HazelcastInstance> members = new ArrayList<>();
    private final int backups;

    TestCluster(int size, int backups) {
        this.backups = backups;
        for (int i = 0; i < size; i++) {
            members.add(Hazelcast.newHazelcastInstance(config()));
        }
    }

    private Config config() {
        Config config = new Config().setClusterName(name);
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.setProperty("hazelcast.logging.type", "none");
        config.getJetConfig().setEnabled(false);
        config.getNetworkConfig().setPort(5901).setPortAutoIncrement(true).setPortCount(50);
        config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        JoinConfig join = config.getNetworkConfig().getJoin();
        join.getAutoDetectionConfig().setEnabled(false);
        join.getMulticastConfig().setEnabled(false);
        join.getTcpIpConfig().setEnabled(true);
        for (int port = 5901; port < 5906; port++) {
            join.getTcpIpConfig().addMember("127.0.0.1:" + port);
        }
        config.addMapConfig(new MapConfig("*").setBackupCount(backups));
        return config;
    }

    HazelcastInstance member(int i) {
        return members.get(i);
    }

    /** What DR-09 does: posting lists that only grow, and the metadata. */
    static void write(HazelcastInstance hazelcast, List<IndexedBook> books) {
        for (IndexedBook book : books) {
            hazelcast.<Integer, BookMetadata>getMap(HazelcastIndexReader.BOOKS).set(book.id().value(), book.metadata());
            for (String term : book.terms()) {
                hazelcast.<String, int[]>getMap(HazelcastIndexReader.POSTINGS).merge(term, new int[]{book.id().value()},
                        TestCluster::union);
            }
        }
    }

    private static int[] union(int[] a, int[] b) {
        TreeSet<Integer> all = new TreeSet<>();
        for (int x : a) {
            all.add(x);
        }
        for (int x : b) {
            all.add(x);
        }
        return all.stream().mapToInt(Integer::intValue).toArray();
    }

    void clear() {
        member(0).getMap(HazelcastIndexReader.POSTINGS).clear();
        member(0).getMap(HazelcastIndexReader.BOOKS).clear();
    }

    @Override
    public void close() {
        members.forEach(m -> m.getLifecycleService().terminate());
    }
}
