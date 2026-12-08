package es.ulpgc.bigdata.core.application.contract;

import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StaleTokenException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract of {@link IndexPublisher}, and the regression of FB-2: a published version never
 * changes, and a publisher that lost its lease cannot publish.
 */
public abstract class IndexPublisherContract {

    protected static final NodeId NODE_1 = new NodeId("node-1");
    protected static final NodeId NODE_2 = new NodeId("node-2");
    protected static final FencingToken TOKEN_1 = new FencingToken(LeaseRole.PUBLISHER, NODE_1, 1);
    protected static final FencingToken TOKEN_2 = new FencingToken(LeaseRole.PUBLISHER, NODE_2, 2);

    protected MutableClock clock;
    protected IndexPublisher publisher;

    /** A publisher where nothing was published. */
    protected abstract IndexPublisher newPublisher(MutableClock clock);

    /**
     * Makes these books written with the design's IndexWriter, for adapters that need them to
     * publish (design A builds the version's artifact from them). Nothing by default.
     */
    protected void givenWritten(Set<BookId> books) {
    }

    protected static Set<BookId> books(int... ids) {
        return Arrays.stream(ids).mapToObj(BookId::new).collect(Collectors.toSet());
    }

    private Manifest publish(Set<BookId> books, FencingToken token) {
        givenWritten(books);
        return publisher.publish(books, token);
    }

    @BeforeEach
    void createPublisher() {
        clock = new MutableClock();
        publisher = newPublisher(clock);
    }

    @Test
    void beforeAnyPublicationTheCurrentVersionIsTheEmptyOne() {
        assertEquals(Manifest.EMPTY, publisher.current());
        assertEquals(Optional.of(Manifest.EMPTY), publisher.manifest(0));
        assertEquals(Optional.empty(), publisher.manifest(1));
    }

    @Test
    void aPublicationCreatesTheNextVersionWithAllItsBooks() {
        Manifest v1 = publish(books(3, 1), TOKEN_1);
        Manifest v2 = publish(books(2), TOKEN_1);

        assertEquals(1, v1.version());
        assertEquals(2, v2.version());
        assertEquals(new java.util.TreeSet<>(books(1, 2, 3)), v2.books());
        assertEquals(Manifest.digestOf(books(1, 2, 3)), v2.booksDigest());
        assertEquals(TOKEN_1.value(), v2.token());
        assertEquals(NODE_1, v2.publishedBy());
        assertEquals(v2, publisher.current());
    }

    @Test
    void publishingOnlyKnownBooksCreatesNoVersion() {
        Manifest v1 = publish(books(1, 2), TOKEN_1);

        assertEquals(v1, publish(books(2), TOKEN_1));
        assertEquals(v1, publish(books(), TOKEN_1));
        assertEquals(Optional.empty(), publisher.manifest(2));
    }

    @Test
    void publishingNothingOnAnEmptyIndexKeepsVersionZero() {
        assertEquals(Manifest.EMPTY, publish(books(), TOKEN_1));
    }

    /** FB-2: replicas that load V before and after later publications see the same books. */
    @Test
    void aPublishedVersionNeverChanges() {
        Manifest v1 = publish(books(1, 2), TOKEN_1);

        publish(books(3), TOKEN_1);
        publish(books(4), TOKEN_2);

        assertEquals(Optional.of(v1), publisher.manifest(1));
        assertEquals(v1.booksDigest(), publisher.manifest(1).orElseThrow().booksDigest());
    }

    /** FB-2: once a newer holder published, the old one cannot. */
    @Test
    void anOlderTokenCannotPublishAfterANewerOne() {
        publish(books(1), TOKEN_2);

        StaleTokenException e = assertThrows(StaleTokenException.class, () -> publish(books(2), TOKEN_1));

        assertEquals(TOKEN_2.value(), e.newest());
        assertEquals(1, publisher.current().version());
        assertEquals(new java.util.TreeSet<>(books(1)), publisher.current().books());
    }

    /**
     * FB-2: a new holder that has not published yet already stops the old one, because it fenced
     * the store right after taking the lease.
     */
    @Test
    void aFencedStoreRejectsTheOldHolderBeforeTheNewOnePublishes() {
        publish(books(1), TOKEN_1);

        publisher.fence(TOKEN_2);

        assertThrows(StaleTokenException.class, () -> publish(books(2), TOKEN_1));
        assertEquals(1, publisher.current().version());
        assertEquals(2, publish(books(2), TOKEN_2).version());
    }

    @Test
    void fencingIsIdempotentAndRejectsOlderTokens() {
        publisher.fence(TOKEN_2);
        publisher.fence(TOKEN_2);

        assertThrows(StaleTokenException.class, () -> publisher.fence(TOKEN_1));
    }

    @Test
    void onlyPublisherTokensAreAccepted() {
        FencingToken coordinator = new FencingToken(LeaseRole.COORDINATOR, NODE_1, 7);

        assertThrows(IllegalArgumentException.class, () -> publish(books(1), coordinator));
        assertThrows(IllegalArgumentException.class, () -> publisher.fence(coordinator));
        assertEquals(Manifest.EMPTY, publisher.current());
    }

    /** Concurrent calls (same holder, several threads) give consecutive versions, each a superset of the last. */
    @Test
    void concurrentPublicationsNeverLoseOrReuseAVersion() throws Exception {
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Callable<Manifest>> calls = new ArrayList<>();
            for (int t = 1; t <= threads; t++) {
                Set<BookId> mine = books(t * 10, t * 10 + 1);
                givenWritten(mine);
                calls.add(() -> publisher.publish(mine, TOKEN_1));
            }
            Set<Long> versions = new HashSet<>();
            for (Future<Manifest> result : pool.invokeAll(calls)) {
                versions.add(result.get().version());
            }
            assertEquals(threads, versions.size(), "two calls got the same version");

            Manifest last = publisher.current();
            assertEquals(threads, last.version());
            assertEquals(2 * threads, last.books().size());
            for (long v = 1; v < last.version(); v++) {
                Set<BookId> before = publisher.manifest(v).orElseThrow().books();
                Set<BookId> after = publisher.manifest(v + 1).orElseThrow().books();
                assertTrue(after.containsAll(before), "version " + (v + 1) + " lost books of " + v);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
