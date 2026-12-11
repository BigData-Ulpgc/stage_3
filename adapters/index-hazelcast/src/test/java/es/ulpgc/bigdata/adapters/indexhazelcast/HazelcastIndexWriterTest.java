package es.ulpgc.bigdata.adapters.indexhazelcast;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import es.ulpgc.bigdata.core.application.contract.IndexWriterContract;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexBatch;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link IndexWriterContract} against 2 real Hazelcast members, written through a client as the
 * workers do (plan §6, DR-09), plus what only a cluster shows: concurrent indexers on the same
 * terms, and a member that dies.
 */
class HazelcastIndexWriterTest extends IndexWriterContract<HazelcastIndexWriter> {

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    static TestCluster cluster;
    static HazelcastInstance client;

    @BeforeAll
    static void start() {
        cluster = new TestCluster(2);
        client = cluster.client();
    }

    @AfterAll
    static void stop() {
        cluster.close();
    }

    @Override
    protected HazelcastIndexWriter newWriter() {
        cluster.clear();
        return new HazelcastIndexWriter(client, TIMEOUT);
    }

    @Override
    protected List<BookId> storedPostings(HazelcastIndexWriter writer, String term) {
        return ids(cluster.member(1).<String, int[]>getMap(HazelcastIndexWriter.POSTINGS).get(term));
    }

    private static List<BookId> ids(int[] list) {
        return list == null ? List.of() : Arrays.stream(list).mapToObj(BookId::new).toList();
    }

    @Test
    void theMetadataOfEveryBookIsInTheBooksMap() {
        IndexedBook first = book(7, "whale");
        IndexedBook second = book(3, "sea");
        writer.add(IndexBatch.of(first, second));

        IMap<Integer, BookMetadata> books = cluster.member(0).getMap(HazelcastIndexWriter.BOOKS);
        assertEquals(first.metadata(), books.get(7));
        assertEquals(second.metadata(), books.get(3));
        assertEquals(2, books.size());
    }

    @Test
    void aPostingListIsAnAscendingIntArrayWhateverTheOrderOfWriting() {
        writer.add(IndexBatch.of(book(30, "whale")));
        writer.add(IndexBatch.of(book(4, "whale"), book(1000, "whale")));
        writer.add(IndexBatch.of(book(12, "whale"), book(4, "whale")));

        assertArrayEquals(new int[]{4, 12, 30, 1000},
                cluster.member(0).<String, int[]>getMap(HazelcastIndexWriter.POSTINGS).get("whale"));
    }

    @Test
    void indexersWritingTheSameTermsAtOnceLoseNothing() throws Exception {
        int indexers = 8;
        int booksEach = 25;
        ExecutorService pool = Executors.newFixedThreadPool(indexers);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < indexers; i++) {
                int first = i * booksEach + 1;
                // Half of the indexers write from a client, half from a member: both are workers.
                HazelcastIndexWriter own = new HazelcastIndexWriter(i % 2 == 0 ? cluster.client() : cluster.member(i % 2),
                        TIMEOUT);
                done.add(pool.submit(() -> {
                    for (int id = first; id < first + booksEach; id++) {
                        own.add(IndexBatch.of(book(id, "whale", "sea", "word" + id % 7)));
                    }
                }));
            }
            for (Future<?> f : done) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }

        List<BookId> all = IntStream.rangeClosed(1, indexers * booksEach).mapToObj(BookId::new).toList();
        assertEquals(all, storedPostings(writer, "whale"));
        assertEquals(all, storedPostings(writer, "sea"));
        assertEquals(all.stream().filter(id -> id.value() % 7 == 3).toList(), storedPostings(writer, "word3"));
    }

    @Test
    void aBatchOfManyTermsReachesEveryPartition() {
        String[] terms = IntStream.range(0, 3000).mapToObj(i -> "term" + i).toArray(String[]::new);
        writer.add(IndexBatch.of(book(1, terms), book(2, "term7")));

        IMap<String, int[]> postings = cluster.member(0).getMap(HazelcastIndexWriter.POSTINGS);
        assertEquals(3000, postings.size());
        assertArrayEquals(new int[]{1, 2}, postings.get("term7"));
        assertArrayEquals(new int[]{1}, postings.get("term2999"));
    }

    @Test
    void killingAMemberLosesNoPostings() {
        try (TestCluster three = new TestCluster(3)) {
            HazelcastIndexWriter writer = new HazelcastIndexWriter(three.client(), TIMEOUT);
            List<IndexedBook> books = IntStream.rangeClosed(1, 100)
                    .mapToObj(id -> book(id, "whale", "word" + id)).toList();
            writer.add(new IndexBatch(books));
            // One backup survives one failure once the backups are in sync. Killing a member while the
            // just-formed cluster is still migrating partitions did lose postings (7 of 15 rounds).
            three.awaitSafe();

            three.member(2).getLifecycleService().terminate();

            IMap<String, int[]> postings = three.member(0).getMap(HazelcastIndexWriter.POSTINGS);
            assertEquals(101, postings.size());
            assertArrayEquals(IntStream.rangeClosed(1, 100).toArray(), postings.get("whale"));
            assertEquals(100, three.member(1).getMap(HazelcastIndexWriter.BOOKS).size());

            // and the survivors keep accepting batches
            writer.add(IndexBatch.of(book(101, "whale")));
            assertEquals(101, three.member(1).<String, int[]>getMap(HazelcastIndexWriter.POSTINGS).get("whale").length);
        }
    }

    @Test
    void withoutTheClusterTheBatchIsToBeRetried() {
        TestCluster gone = new TestCluster(1);
        HazelcastInstance member = gone.member(0);
        HazelcastIndexWriter writer = new HazelcastIndexWriter(member, TIMEOUT);
        gone.close();

        assertThrows(StorageUnavailableException.class, () -> writer.add(IndexBatch.of(book(1, "whale"))));
    }

    @Test
    void theBatchIsGroupedIntoOnePostingListPerTerm() {
        var postings = HazelcastIndexWriter.postingsOf(IndexBatch.of(book(9, "whale", "sea"), book(2, "whale")));

        assertArrayEquals(new int[]{2, 9}, postings.get("whale"));
        assertArrayEquals(new int[]{9}, postings.get("sea"));
        assertNull(postings.get("captain"));
    }
}
