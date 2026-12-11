package es.ulpgc.bigdata.core.application.integrity;

import es.ulpgc.bigdata.core.application.fake.InMemoryDocumentStore;
import es.ulpgc.bigdata.core.application.fake.InMemoryIndexPublisher;
import es.ulpgc.bigdata.core.application.fake.InMemoryWorkCoordinator;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.integrity.IntegrityReport.Kind;
import es.ulpgc.bigdata.core.application.integrity.IntegrityReport.Problem;
import es.ulpgc.bigdata.core.application.integrity.IntegrityReport.Verdict;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.RawBook;
import es.ulpgc.bigdata.core.domain.book.StoredBook;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.Stage;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckIntegrityTest {

    private static final NodeId NODE = new NodeId("node-1");
    private static final FencingToken TOKEN = new FencingToken(LeaseRole.PUBLISHER, NODE, 1);

    private final MutableClock clock = new MutableClock();
    private final InMemoryWorkCoordinator coordinator = new InMemoryWorkCoordinator(clock, Duration.ofSeconds(60), 3);
    private final InMemoryDocumentStore documents = new InMemoryDocumentStore();
    private final InMemoryIndexPublisher index = new InMemoryIndexPublisher(clock);
    private final CheckIntegrity integrity = new CheckIntegrity(coordinator, documents, index, clock);

    @Test
    void anEmptyClusterIsOk() {
        IntegrityReport report = integrity.check(Optional.empty(), 10);

        assertEquals(Verdict.OK, report.verdict());
        assertEquals(0, report.currentVersion());
        assertEquals(List.of(), report.problems());
        assertEquals(BookState.values().length, report.books().size());
    }

    @Test
    void booksPublishedAllTheWayAreOk() {
        List<BookId> books = ids(1, 5);
        books.forEach(this::publish);

        IntegrityReport report = integrity.check(Optional.of(books), 3);

        assertEquals(Verdict.OK, report.verdict(), report.problems().toString());
        assertEquals(5, report.books().get(BookState.PUBLISHED));
        assertEquals(5, report.currentBooks());
        assertEquals(3, report.contentChecked());
    }

    @Test
    void booksStillMovingAreSettlingNotBroken() {
        publish(new BookId(1));
        download(new BookId(3));
        coordinator.seed(List.of(new BookId(2)));          // after: the fake hands out books in seeding order

        IntegrityReport report = integrity.check(Optional.of(ids(1, 3)), 10);

        assertEquals(Verdict.SETTLING, report.verdict(), report.problems().toString());
        assertEquals(1, report.books().get(BookState.PENDING));
        assertEquals(1, report.books().get(BookState.DOWNLOADED));
    }

    @Test
    void aSeededBookTheClusterDoesNotKnowIsLost() {
        publish(new BookId(1));

        IntegrityReport report = integrity.check(Optional.of(ids(1, 3)), 0);

        assertEquals(Verdict.BROKEN, report.verdict());
        assertEquals(List.of(problem(Kind.LOST, 2, 3)), report.problems());
    }

    @Test
    void aDownloadedBookWithoutItsDocumentIsNotStored() {
        BookId book = new BookId(7);
        coordinator.seed(List.of(book));
        coordinator.complete(claim(Stage.INGESTION));        // DOWNLOADED, but nothing was stored

        assertEquals(List.of(problem(Kind.NOT_STORED, 7)), integrity.check(Optional.empty(), 5).problems());
    }

    @Test
    void contentThatNoLongerMatchesItsChecksumIsCorrupt() {
        BookId book = new BookId(8);
        coordinator.seed(List.of(book));
        Claim claim = claim(Stage.INGESTION);
        documents.save(new StoredBook(book, "Title: 8", "body", "sha256:not-this-content", NODE, clock.instant()));
        documents.markReady(book);
        coordinator.complete(claim);

        IntegrityReport report = integrity.check(Optional.empty(), 5);

        assertEquals(Verdict.BROKEN, report.verdict());
        assertEquals(List.of(problem(Kind.CORRUPT_CONTENT, 8)), report.problems());
    }

    @Test
    void theSampleOfContentIsSpreadAndBounded() {
        ids(1, 50).forEach(this::download);

        assertEquals(10, integrity.check(Optional.empty(), 10).contentChecked());
        assertEquals(50, integrity.check(Optional.empty(), 500).contentChecked());
        assertEquals(0, integrity.check(Optional.empty(), 0).contentChecked());
    }

    @Test
    void aBookInTheIndexThatTheClusterDoesNotKnowIsBroken() {
        index.publish(Set.of(new BookId(4)), TOKEN);

        IntegrityReport report = integrity.check(Optional.empty(), 0);

        assertEquals(Verdict.BROKEN, report.verdict());
        assertEquals(List.of(problem(Kind.IN_INDEX_WITHOUT_STATE, 4)), report.problems());
    }

    /** After the cluster lost its state (CF-10): seeded again, while CURRENT still serves the book. */
    @Test
    void aBookInTheIndexThatIsBeingProcessedAgainIsSettling() {
        coordinator.seed(List.of(new BookId(4)));
        index.publish(Set.of(new BookId(4)), TOKEN);

        IntegrityReport report = integrity.check(Optional.empty(), 0);

        assertEquals(Verdict.SETTLING, report.verdict());
        assertEquals(List.of(problem(Kind.REPROCESSING, 4)), report.problems());
    }

    /** A claim that expires while the states are read one by one: the book goes from INGESTING back to PENDING. */
    @Test
    void aBookThatMovesBackDuringTheCheckIsNotLost() {
        BookId book = new BookId(7);
        coordinator.seed(List.of(book));
        claim(Stage.INGESTION);
        CheckIntegrity racing = new CheckIntegrity(movingBackBefore(BookState.INGESTING), documents, index, clock);

        IntegrityReport report = racing.check(Optional.of(List.of(book)), 0);

        assertEquals(Verdict.SETTLING, report.verdict(), report.problems().toString());
        assertEquals(List.of(), report.problems());
        assertEquals(1, report.books().get(BookState.PENDING));
    }

    @Test
    void aPublishedBookOutsideCurrentIsMissingFromTheIndex() {
        index(new BookId(5));
        coordinator.markPublished(List.of(new BookId(5)));   // PUBLISHED, but no version contains it

        IntegrityReport report = integrity.check(Optional.empty(), 0);

        assertEquals(Verdict.BROKEN, report.verdict());
        assertEquals(List.of(problem(Kind.MISSING_FROM_INDEX, 5)), report.problems());
    }

    @Test
    void aBookPublishedButNotMarkedYetIsSettling() {
        index(new BookId(6));
        index.publish(Set.of(new BookId(6)), TOKEN);       // the publisher marks it on its next step

        IntegrityReport report = integrity.check(Optional.empty(), 0);

        assertEquals(Verdict.SETTLING, report.verdict());
        assertEquals(List.of(problem(Kind.NOT_MARKED_YET, 6)), report.problems());
    }

    @Test
    void manyBooksWithAProblemAreCountedAllButListedFirst() {
        IntegrityReport report = integrity.check(Optional.of(ids(1, 100)), 0);

        Problem lost = report.problems().get(0);
        assertEquals(100, lost.count());
        assertEquals(ids(1, CheckIntegrity.MAX_LISTED), lost.examples());
    }

    @Test
    void aStoreThatDoesNotAnswerIsUnreachableNotLost() {
        publish(new BookId(1));
        CheckIntegrity blind = new CheckIntegrity(coordinator, new DownDocuments(), index, clock);

        IntegrityReport report = blind.check(Optional.of(ids(1, 3)), 5);

        assertEquals(Verdict.UNREACHABLE, report.verdict());
        assertEquals(Optional.of("document store (MongoDB) unavailable"), report.unreachable());
        assertEquals(List.of(), report.problems());
    }

    @Test
    void aManifestWhoseDigestDoesNotMatchIsCorrupt() {
        CheckIntegrity check = new CheckIntegrity(coordinator, documents, new CorruptIndex(), clock);

        IntegrityReport report = check.check(Optional.empty(), 0);

        assertEquals(Verdict.BROKEN, report.verdict());
        assertTrue(report.problems().contains(new Problem(Kind.CORRUPT_MANIFEST, 1, List.of())));
    }

    // ---------------------------------------------------------------- the pipeline, by hand

    /**
     * The coordinator, but just before {@code idsIn(state)} the claims expire and go back to their
     * queue: what a dead worker causes in the middle of a check.
     */
    private WorkCoordinator movingBackBefore(BookState state) {
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().equals("idsIn") && args[0] == state) {
                clock.advance(Duration.ofMinutes(5));
                coordinator.requeueExpired();
            }
            try {
                return method.invoke(coordinator, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        return (WorkCoordinator) Proxy.newProxyInstance(WorkCoordinator.class.getClassLoader(),
                new Class<?>[] {WorkCoordinator.class}, handler);
    }

    private void download(BookId book) {
        coordinator.seed(List.of(book));
        Claim claim = claim(Stage.INGESTION);
        documents.save(StoredBook.of(new RawBook(book, "Title: " + book, "body of " + book), NODE, clock.instant()));
        documents.markReady(book);
        coordinator.complete(claim);
    }

    private void index(BookId book) {
        download(book);
        coordinator.complete(claim(Stage.INDEXING));
    }

    private void publish(BookId book) {
        index(book);
        index.publish(Set.of(book), TOKEN);
        coordinator.markPublished(List.of(book));
    }

    private Claim claim(Stage stage) {
        try {
            return coordinator.claim(stage, NODE, Duration.ZERO).orElseThrow();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static List<BookId> ids(int from, int to) {
        return IntStream.rangeClosed(from, to).mapToObj(BookId::new).toList();
    }

    private static Problem problem(Kind kind, int... books) {
        return new Problem(kind, books.length, IntStream.of(books).mapToObj(BookId::new).toList());
    }

    private static final class DownDocuments implements DocumentStore {

        @Override
        public void save(StoredBook book) {
            throw down();
        }

        @Override
        public void markReady(BookId id) {
            throw down();
        }

        @Override
        public Optional<StoredBook> findReady(BookId id) {
            throw down();
        }

        @Override
        public Set<BookId> readyIds() {
            throw down();
        }

        private static StorageUnavailableException down() {
            return new StorageUnavailableException("document store (MongoDB)");
        }
    }

    /** What a MongoDB adapter throws when it reads a manifest whose books_digest was tampered with. */
    private static final class CorruptIndex implements IndexPublisher {

        @Override
        public Manifest publish(Set<BookId> newBooks, FencingToken token) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void fence(FencingToken token) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Manifest current() {
            throw new IllegalArgumentException("books_digest does not match the books of version 3");
        }

        @Override
        public Optional<Manifest> manifest(long version) {
            throw new UnsupportedOperationException();
        }
    }
}
