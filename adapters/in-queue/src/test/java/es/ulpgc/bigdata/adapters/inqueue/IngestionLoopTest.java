package es.ulpgc.bigdata.adapters.inqueue;

import es.ulpgc.bigdata.core.application.fake.InMemoryBookSource;
import es.ulpgc.bigdata.core.application.fake.InMemoryDocumentStore;
import es.ulpgc.bigdata.core.application.fake.InMemoryWorkCoordinator;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.ingest.IngestBook;
import es.ulpgc.bigdata.core.application.ingest.IngestFromQueue;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.task.BookState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(20)
class IngestionLoopTest {

    private static final NodeId NODE = new NodeId("node-1");
    private static final Duration CLAIM_WAIT = Duration.ofMillis(20);

    private final MutableClock clock = new MutableClock();
    private final InMemoryWorkCoordinator coordinator = new InMemoryWorkCoordinator(clock, Duration.ofSeconds(120), 3);
    private final List<Duration> pauses = new CopyOnWriteArrayList<>();

    @Test
    void severalThreadsIngestEveryBook() throws InterruptedException {
        List<BookId> books = IntStream.rangeClosed(1, 40).mapToObj(BookId::new).toList();
        coordinator.seed(books);

        try (IngestionLoop loop = loopOn(new InMemoryDocumentStore(), books, 4)) {
            loop.start();
            await(() -> coordinator.idsIn(BookState.DOWNLOADED).size() == books.size());
        }

        assertEquals(List.of(), pauses);
    }

    /** Contract v2 §5: the book goes back at once, so the thread must not claim it again at once. */
    @Test
    void aStoreOutagePausesTheThreadLongerEachTime() throws InterruptedException {
        BookId book = new BookId(1342);
        coordinator.seed(List.of(book));

        try (IngestionLoop loop = loopOn(new DownStore(), List.of(book), 1)) {
            loop.start();
            await(() -> pauses.size() >= 4);
        }

        assertEquals(List.of(1L, 2L, 4L, 8L), pauses.subList(0, 4).stream().map(Duration::toSeconds).toList());
        assertEquals(Optional.of(BookState.PENDING), coordinator.state(book), "an outage never fails the book");
    }

    @Test
    void closingStopsEveryThread() throws InterruptedException {
        IngestionLoop loop = loopOn(new InMemoryDocumentStore(), List.of(), 3);
        loop.start();
        assertTrue(loop.isRunning());

        loop.close();

        assertFalse(loop.isRunning());
    }

    private IngestionLoop loopOn(DocumentStore store, List<BookId> books, int threads) {
        Map<BookId, String> texts = books.stream().collect(Collectors.toMap(Function.identity(), IngestionLoopTest::text));
        IngestBook ingest = new IngestBook(new InMemoryBookSource(texts), store, NODE, clock);
        return new IngestionLoop(new IngestFromQueue(coordinator, ingest, NODE, CLAIM_WAIT), threads, pause -> {
            pauses.add(pause);
            Thread.sleep(1);
        });
    }

    private static String text(BookId id) {
        return "Title: Book " + id + "\n\n*** START OF THE PROJECT GUTENBERG EBOOK " + id + " ***\nbody\n"
                + "*** END OF THE PROJECT GUTENBERG EBOOK " + id + " ***\n";
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        while (!condition.getAsBoolean()) {
            Thread.sleep(5);
        }
    }

    /** MongoDB down: every operation is an outage. */
    private static final class DownStore implements DocumentStore {

        @Override
        public void save(StoredBook book) {
            throw new StorageUnavailableException("document store");
        }

        @Override
        public void markReady(BookId id) {
            throw new StorageUnavailableException("document store");
        }

        @Override
        public Optional<StoredBook> findReady(BookId id) {
            throw new StorageUnavailableException("document store");
        }

        @Override
        public Set<BookId> readyIds() {
            throw new StorageUnavailableException("document store");
        }
    }
}
