package es.ulpgc.bigdata.adapters.searchhazelcast;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.core.HazelcastInstance;
import es.ulpgc.bigdata.adapters.searchhazelcast.HazelcastIndexReader.Mode;
import es.ulpgc.bigdata.core.application.contract.IndexReaderContract;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Against two real members: the contract in each way of reading, and what is special of design B. */
class HazelcastIndexReaderTest {

    static TestCluster cluster;
    static HazelcastInstance client;

    @BeforeAll
    static void start() {
        cluster = new TestCluster(2, 1);
        ClientConfig config = new ClientConfig().setClusterName(cluster.name);
        config.getNetworkConfig().addAddress("127.0.0.1:"
                + cluster.member(0).getCluster().getLocalMember().getAddress().getPort());
        config.setProperty("hazelcast.logging.type", "none");
        client = HazelcastClient.newHazelcastClient(config);
    }

    @AfterAll
    static void stop() {
        client.shutdown();
        cluster.close();
    }

    @BeforeEach
    void clear() {
        cluster.clear();
    }

    static HazelcastIndexReader reader(HazelcastInstance hazelcast, Mode mode, List<LookupTrace> trace) {
        return new HazelcastIndexReader(hazelcast, mode, Duration.ofSeconds(10), trace::add);
    }

    abstract static class Contract extends IndexReaderContract {
        final HazelcastInstance hazelcast;
        final Mode mode;

        Contract(HazelcastInstance hazelcast, Mode mode) {
            this.hazelcast = hazelcast;
            this.mode = mode;
        }

        @Override
        protected IndexReader emptyReader() {
            return reader(hazelcast, mode, new ArrayList<>());
        }

        @Override
        protected IndexReader readerServing(Manifest manifest, List<IndexedBook> written) {
            TestCluster.write(hazelcast, written);
            HazelcastIndexReader reader = reader(hazelcast, mode, new ArrayList<>());
            reader.load(manifest);
            return reader;
        }

        static IndexedBook aBook(int id, String... terms) {
            return book(id, "en", terms);
        }

        static Manifest aManifest(long version, int... ids) {
            return manifest(version, ids);
        }
    }

    @Nested
    class MemberExecutor extends Contract {
        MemberExecutor() {
            super(cluster.member(0), Mode.EXECUTOR);
        }
    }

    @Nested
    class MemberRemoteRead extends Contract {
        MemberRemoteRead() {
            super(cluster.member(0), Mode.REMOTE_READ);
        }
    }

    @Nested
    class ClientExecutor extends Contract {
        ClientExecutor() {
            super(client, Mode.EXECUTOR);
        }
    }

    @Nested
    class ClientRemoteRead extends Contract {
        ClientRemoteRead() {
            super(client, Mode.REMOTE_READ);
        }
    }

    static final String[] TERMS = IntStream.range(0, 20).mapToObj(i -> "term" + i).toArray(String[]::new);

    @Test
    void eachTermIsLookedUpOnTheMemberThatOwnsIt() {
        TestCluster.write(cluster.member(0), List.of(Contract.aBook(1, TERMS), Contract.aBook(2, "term0")));
        List<LookupTrace> trace = new ArrayList<>();
        HazelcastIndexReader reader = reader(cluster.member(0), Mode.EXECUTOR, trace);
        reader.load(Contract.aManifest(1, 1, 2));

        Map<String, List<BookId>> postings = reader.postings(reader.current().orElseThrow(), Set.of(TERMS));

        assertEquals(20, postings.values().stream().filter(l -> !l.isEmpty()).count());
        assertEquals(2, trace.size(), "one task per member: " + trace);
        assertEquals(21, trace.stream().mapToInt(LookupTrace::postings).sum());
        for (LookupTrace task : trace) {
            assertFalse(task.fallback());
            assertEquals(Set.of(task.member()), task.terms().stream().map(term -> cluster.member(0)
                    .getPartitionService().getPartition(term).getOwner().getAddress().toString())
                    .collect(Collectors.toSet()));
        }
    }

    /** FB-2: the replica that loads V after more books were written sees the same V. */
    @Test
    void aReplicaStartedLaterHasTheSameDigestAndAnswersAtTheSameVersion() {
        TestCluster.write(cluster.member(0), List.of(Contract.aBook(1, "sea"), Contract.aBook(2, "sea")));
        Manifest v1 = Contract.aManifest(1, 1, 2);
        HazelcastIndexReader early = reader(cluster.member(0), Mode.EXECUTOR, new ArrayList<>());
        early.load(v1);
        TestCluster.write(cluster.member(0), List.of(Contract.aBook(3, "sea")));
        HazelcastIndexReader late = reader(cluster.member(1), Mode.EXECUTOR, new ArrayList<>());
        late.load(v1);

        assertEquals(early.current(), late.current());
        IndexSnapshot snapshot = late.current().orElseThrow();
        assertEquals(early.postings(snapshot, Set.of("sea")), late.postings(snapshot, Set.of("sea")));
        assertEquals(early.books(snapshot), late.books(snapshot));
    }

    @Test
    void aVersionWithBooksMissingFromTheClusterIsNotServed() {
        TestCluster.write(cluster.member(0), List.of(Contract.aBook(1, "sea")));
        HazelcastIndexReader reader = reader(cluster.member(0), Mode.EXECUTOR, new ArrayList<>());
        reader.load(Contract.aManifest(1, 1));

        assertThrows(IndexUnavailableException.class, () -> reader.load(Contract.aManifest(2, 1, 2)));
        assertEquals(1, reader.current().orElseThrow().version());
    }

    @Test
    void theQuorumIsTheNumberOfMembers() {
        HazelcastIndexReader reader = reader(client, Mode.EXECUTOR, new ArrayList<>());
        assertEquals(Optional.empty(), reader.problem(2));
        assertTrue(reader.problem(3).orElseThrow().contains("2 member(s), needs 3"));
    }

    @Test
    void killingAMemberLosesNoPostingsAndQueriesGoOn() {
        try (TestCluster three = new TestCluster(3, 1)) {
            TestCluster.write(three.member(0), List.of(Contract.aBook(1, TERMS), Contract.aBook(2, TERMS)));
            HazelcastIndexReader reader = reader(three.member(0), Mode.EXECUTOR, new ArrayList<>());
            reader.load(Contract.aManifest(1, 1, 2));
            IndexSnapshot snapshot = reader.current().orElseThrow();
            Map<String, List<BookId>> before = reader.postings(snapshot, Set.of(TERMS));

            Thread killer = new Thread(() -> three.member(2).getLifecycleService().terminate());
            killer.start();
            for (int i = 0; i < 300; i++) {
                assertEquals(before, reader.postings(snapshot, Set.of(TERMS)));
            }
            assertEquals(Optional.empty(), reader.problem(2));
        }
    }

    @Test
    void aLostPartitionIsAnErrorNeverAnEmptyAnswer() throws Exception {
        try (TestCluster fragile = new TestCluster(2, 0)) {       // no backups
            TestCluster.write(fragile.member(0), List.of(Contract.aBook(1, TERMS)));
            HazelcastIndexReader reader = reader(fragile.member(0), Mode.EXECUTOR, new ArrayList<>());
            reader.load(Contract.aManifest(1, 1));
            fragile.member(1).getLifecycleService().terminate();
            for (int i = 0; i < 100 && reader.problem(1).isEmpty(); i++) {
                Thread.sleep(100);
            }
            assertTrue(reader.problem(1).orElseThrow().contains("lost"));
            assertThrows(IndexUnavailableException.class,
                    () -> reader.postings(reader.current().orElseThrow(), Set.of("term0")));
        }
    }
}
