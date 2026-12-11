package es.ulpgc.bigdata.core.application.integrity;

import es.ulpgc.bigdata.core.application.integrity.IntegrityReport.Kind;
import es.ulpgc.bigdata.core.application.integrity.IntegrityReport.Problem;
import es.ulpgc.bigdata.core.application.integrity.IntegrityReport.Verdict;
import es.ulpgc.bigdata.core.application.port.DocumentStore;
import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.task.BookState;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The integrity check of the cluster (CF-08), run before and after each failure test. It reads
 * the three stores, in the order in which the pipeline writes them, so a book moving forward
 * during the check is not taken for a lost one. A book can also move BACK while the states are
 * read one by one (an expired claim requeued, a retry): before calling a book lost or out of
 * place, its state is read again.
 *
 * <ol>
 *   <li>the state of every book (coordination): a seeded book the cluster does not know, even when
 *       asked again, is LOST;</li>
 *   <li>the ready documents: a book DOWNLOADED or later without one is NOT_STORED, and a sample of
 *       them is read back to compare its content with its sha256 (CORRUPT_CONTENT);</li>
 *   <li>the version CURRENT points to: its manifest must match its digest, every PUBLISHED book must
 *       be in it, and every book in it must be INDEXED or PUBLISHED. One that the cluster is
 *       processing again is REPROCESSING, not broken: the index still serves it, and the pipeline
 *       is redoing it (after the cluster lost its state, CF-10).</li>
 * </ol>
 *
 * A store that does not answer makes the report UNREACHABLE and says which one: that is a store
 * temporarily out of reach, never data lost (plan CF-08).
 */
public final class CheckIntegrity {

    /** Ids listed per problem; the count is always exact. */
    public static final int MAX_LISTED = 20;

    private static final Set<BookState> STORED = EnumSet.of(BookState.DOWNLOADED, BookState.INDEXING,
            BookState.INDEXED, BookState.PUBLISHED);
    private static final Set<BookState> IN_FLIGHT = EnumSet.of(BookState.PENDING, BookState.INGESTING,
            BookState.DOWNLOADED, BookState.INDEXING, BookState.INDEXED);
    private static final Set<BookState> BEFORE_INDEXED = EnumSet.of(BookState.PENDING, BookState.INGESTING,
            BookState.DOWNLOADED, BookState.INDEXING);

    private final WorkCoordinator coordinator;
    private final DocumentStore documents;
    private final IndexPublisher index;
    private final Clock clock;

    public CheckIntegrity(WorkCoordinator coordinator, DocumentStore documents, IndexPublisher index, Clock clock) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.documents = Objects.requireNonNull(documents, "documents");
        this.index = Objects.requireNonNull(index, "index");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * @param seeded        the books that were seeded, to find the lost ones; empty to skip that check
     * @param contentSample how many stored books to read back and compare with their sha256
     */
    public IntegrityReport check(Optional<? extends Collection<BookId>> seeded, int contentSample) {
        if (contentSample < 0) {
            throw new IllegalArgumentException("negative content sample: " + contentSample);
        }
        Instant at = clock.instant();
        try {
            return checkNow(at, seeded, contentSample);
        } catch (StorageUnavailableException e) {
            return IntegrityReport.unreachable(at, e.getMessage());
        }
    }

    private IntegrityReport checkNow(Instant at, Optional<? extends Collection<BookId>> seeded, int contentSample) {
        Map<BookId, BookState> states = states(seeded);
        List<Problem> problems = new ArrayList<>();
        seeded.ifPresent(books -> add(problems, Kind.LOST, books, book -> !states.containsKey(book)));

        Set<BookId> ready = documents.readyIds();
        Set<BookId> stored = withState(states, STORED);
        add(problems, Kind.NOT_STORED, stored, book -> !ready.contains(book));
        List<BookId> sample = evenlySpaced(stored, ready, contentSample);
        add(problems, Kind.CORRUPT_CONTENT, sample, this::contentDoesNotMatch);

        Manifest current;
        try {
            current = index.current();
        } catch (IllegalArgumentException corrupt) {        // Manifest refuses a digest that does not match
            problems.add(new Problem(Kind.CORRUPT_MANIFEST, 1, List.of()));
            return report(at, states, Manifest.EMPTY, sample.size(), problems);
        }
        add(problems, Kind.MISSING_FROM_INDEX, withState(states, EnumSet.of(BookState.PUBLISHED)),
                book -> !current.contains(book));
        add(problems, Kind.NOT_MARKED_YET, current.books(), book -> states.get(book) == BookState.INDEXED);
        Map<BookId, Optional<BookState>> outOfPlace = statesAgain(current.books().stream()
                .filter(book -> !indexedOrPublished(states.get(book))).toList());
        add(problems, Kind.REPROCESSING, outOfPlace.keySet(),
                book -> outOfPlace.get(book).filter(BEFORE_INDEXED::contains).isPresent());
        add(problems, Kind.IN_INDEX_WITHOUT_STATE, outOfPlace.keySet(),
                book -> outOfPlace.get(book).filter(state -> BEFORE_INDEXED.contains(state)
                        || indexedOrPublished(state)).isEmpty());
        return report(at, states, current, sample.size(), problems);
    }

    /** The state of each book read once more: it may have moved since the states were listed. */
    private Map<BookId, Optional<BookState>> statesAgain(List<BookId> books) {
        Map<BookId, Optional<BookState>> again = new HashMap<>();
        books.forEach(book -> again.put(book, coordinator.state(book)));
        return again;
    }

    /**
     * The state of every book, state by state. A seeded book missing from every list is asked for
     * once more: it may have moved back to a state already listed.
     */
    private Map<BookId, BookState> states(Optional<? extends Collection<BookId>> seeded) {
        Map<BookId, BookState> states = new HashMap<>();
        for (BookState state : BookState.values()) {
            coordinator.idsIn(state).forEach(book -> states.put(book, state));
        }
        seeded.ifPresent(books -> books.stream().filter(book -> !states.containsKey(book))
                .forEach(book -> coordinator.state(book).ifPresent(state -> states.put(book, state))));
        return states;
    }

    private boolean contentDoesNotMatch(BookId book) {
        return documents.findReady(book).map(stored -> !stored.matchesContent()).orElse(false);
    }

    private static boolean indexedOrPublished(BookState state) {
        return state == BookState.INDEXED || state == BookState.PUBLISHED;
    }

    private static Set<BookId> withState(Map<BookId, BookState> states, Set<BookState> wanted) {
        Set<BookId> books = new TreeSet<>();
        states.forEach((book, state) -> {
            if (wanted.contains(state)) {
                books.add(book);
            }
        });
        return books;
    }

    /** Up to {@code size} of the stored and ready books, spread over the whole range of ids. */
    private static List<BookId> evenlySpaced(Set<BookId> stored, Set<BookId> ready, int size) {
        List<BookId> candidates = stored.stream().filter(ready::contains).sorted().toList();
        if (size == 0 || candidates.isEmpty()) {
            return List.of();
        }
        double step = Math.max(1.0, (double) candidates.size() / size);
        List<BookId> sample = new ArrayList<>();
        for (double i = 0; i < candidates.size() && sample.size() < size; i += step) {
            sample.add(candidates.get((int) i));
        }
        return sample;
    }

    /** Adds the problem if any of {@code books} has it. */
    private static void add(List<Problem> problems, Kind kind, Collection<BookId> books, Predicate<BookId> has) {
        List<BookId> found = books.stream().filter(has).sorted().toList();
        if (!found.isEmpty()) {
            problems.add(new Problem(kind, found.size(), found.subList(0, Math.min(MAX_LISTED, found.size()))));
        }
    }

    private static IntegrityReport report(Instant at, Map<BookId, BookState> states, Manifest current,
                                          int contentChecked, List<Problem> problems) {
        Map<BookState, Integer> counts = new EnumMap<>(BookState.class);
        for (BookState state : BookState.values()) {
            counts.put(state, 0);
        }
        states.values().forEach(state -> counts.merge(state, 1, Integer::sum));
        return new IntegrityReport(at, verdict(counts, problems), Optional.empty(), counts, current.version(),
                current.books().size(), contentChecked, problems);
    }

    private static Verdict verdict(Map<BookState, Integer> counts, List<Problem> problems) {
        if (problems.stream().anyMatch(problem -> problem.kind().broken())) {
            return Verdict.BROKEN;
        }
        boolean moving = !problems.isEmpty() || IN_FLIGHT.stream().anyMatch(state -> counts.get(state) > 0);
        return moving ? Verdict.SETTLING : Verdict.OK;
    }
}
