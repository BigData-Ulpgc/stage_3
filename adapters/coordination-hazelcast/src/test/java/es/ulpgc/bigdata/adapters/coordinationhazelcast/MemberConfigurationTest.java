package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.config.Config;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.PartitionGroupConfig;
import com.hazelcast.config.YamlConfigBuilder;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.splitbrainprotection.SplitBrainProtection;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.task.BookState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.FileNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * deploy/infra/hazelcast.yaml as the lab members load it (CF-02, ADR 0002): three members, with the
 * majority (2) that deploy/infra/hazelcast.sh computes. PER_MEMBER, because here the three share
 * one machine; the lab uses HOST_AWARE.
 */
class MemberConfigurationTest {

    private static final int FIRST_PORT = 5981;
    private static final int MEMBERS = 3;
    private static final List<BookId> BOOKS = IntStream.rangeClosed(1, 50).mapToObj(BookId::new).toList();

    private final String clusterName = "member-config-test-" + UUID.randomUUID();
    private final List<HazelcastInstance> members = new ArrayList<>();

    @AfterEach
    void stop() {
        members.forEach(member -> member.getLifecycleService().terminate());
    }

    @Test
    void theFileConfiguresTheStructuresOfTheContracts() throws Exception {
        Config config = memberConfig();

        assertEquals(PartitionGroupConfig.MemberGroupType.PER_MEMBER, config.getPartitionGroupConfig().getGroupType());
        assertEquals(2, config.getSplitBrainProtectionConfig("majority").getMinimumClusterSize());
        for (String map : List.of(CoordinationNames.BOOK_STATE, "postings", "books")) {
            assertEquals("majority", config.getMapConfig(map).getSplitBrainProtectionName(), map);
            assertEquals(1, config.getMapConfig(map).getBackupCount(), map);
        }
        for (String queue : List.of(CoordinationNames.INGEST_QUEUE, CoordinationNames.INDEX_QUEUE)) {
            assertEquals("majority", config.getQueueConfig(queue).getSplitBrainProtectionName(), queue);
        }
        assertEquals(2, config.getMapConfig(CoordinationNames.BOOK_STATE).getIndexConfigs().size());
    }

    /** Losing one member of three: the majority goes on, and no book is lost. */
    @Test
    void twoMembersOfThreeKeepWorking() throws Exception {
        startMembers();
        HazelcastWorkCoordinator coordinator = coordinatorOn(0);
        coordinator.seed(BOOKS);
        waitUntilSafe();

        members.get(2).getLifecycleService().terminate();

        assertEquals(BOOKS.size(), coordinator.idsIn(BookState.PENDING).size());
        assertEquals(1, coordinator.seed(List.of(new BookId(51))));
    }

    /** The minority side stops answering, and the coordinator says it is an outage (contract §7). */
    @Test
    void oneMemberOfThreeStopsAnswering() throws Exception {
        startMembers();
        HazelcastWorkCoordinator coordinator = coordinatorOn(0);
        coordinator.seed(BOOKS);
        waitUntilSafe();

        members.get(2).getLifecycleService().terminate();
        members.get(1).getLifecycleService().terminate();
        waitUntilTheMajorityIsLost();

        assertThrows(StorageUnavailableException.class, () -> coordinator.seed(List.of(new BookId(51))));
        assertThrows(StorageUnavailableException.class, () -> coordinator.idsIn(BookState.PENDING));
        assertThrows(StorageUnavailableException.class, coordinator::requeueExpired);
    }

    private HazelcastWorkCoordinator coordinatorOn(int member) {
        return new HazelcastWorkCoordinator(members.get(member), new MutableClock(), Duration.ofSeconds(60), 3);
    }

    private void startMembers() throws Exception {
        for (int i = 0; i < MEMBERS; i++) {
            members.add(Hazelcast.newHazelcastInstance(memberConfig()));
        }
        assertEquals(MEMBERS, members.get(0).getCluster().getMembers().size());
    }

    private void waitUntilSafe() throws InterruptedException {
        for (int i = 0; i < 100 && !members.get(0).getPartitionService().isClusterSafe(); i++) {
            Thread.sleep(100);
        }
        assertTrue(members.get(0).getPartitionService().isClusterSafe(), "the backups are not in place");
    }

    /** The survivor needs a moment to notice that the others are gone; until then it still accepts writes. */
    private void waitUntilTheMajorityIsLost() throws InterruptedException {
        SplitBrainProtection majority = members.get(0).getSplitBrainProtectionService().getSplitBrainProtection("majority");
        for (int i = 0; i < 100 && majority.hasMinimumSize(); i++) {
            Thread.sleep(100);
        }
        assertFalse(majority.hasMinimumSize(), "the survivor has not noticed the loss of the other two");
    }

    /** The file, with the properties of hazelcast.sh and the network of this test instead of HZ_* variables. */
    private Config memberConfig() throws Exception {
        Properties properties = new Properties();
        properties.setProperty("search.split.brain.protection", "true");
        properties.setProperty("search.min.members", Integer.toString(MEMBERS / 2 + 1));
        properties.setProperty("search.partition.group", "PER_MEMBER");
        Config config = new YamlConfigBuilder(Files.newInputStream(configFile())).setProperties(properties).build();
        config.setClusterName(clusterName);
        config.setProperty("hazelcast.phone.home.enabled", "false");
        config.setProperty("hazelcast.logging.type", "none");
        config.getNetworkConfig().getRestApiConfig().setEnabled(false);
        config.getNetworkConfig().setPort(FIRST_PORT).setPortAutoIncrement(true).setPortCount(MEMBERS);
        config.getNetworkConfig().getInterfaces().setEnabled(true).addInterface("127.0.0.1");
        JoinConfig join = config.getNetworkConfig().getJoin();
        IntStream.range(FIRST_PORT, FIRST_PORT + MEMBERS).forEach(port -> join.getTcpIpConfig().addMember("127.0.0.1:" + port));
        return config;
    }

    /** deploy/infra/hazelcast.yaml, found from the module folder where Maven runs the tests. */
    private static Path configFile() throws FileNotFoundException {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path file = dir.resolve("deploy/infra/hazelcast.yaml");
            if (Files.isRegularFile(file)) {
                return file;
            }
        }
        throw new FileNotFoundException("deploy/infra/hazelcast.yaml above " + Path.of("").toAbsolutePath());
    }
}
