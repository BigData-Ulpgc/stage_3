package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.core.HazelcastInstance;
import com.hazelcast.map.IMap;
import com.hazelcast.query.Predicate;
import com.hazelcast.query.Predicates;
import com.hazelcast.transaction.TransactionContext;
import com.hazelcast.transaction.TransactionalMap;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.LeaseLostException;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.FailOutcome;
import es.ulpgc.bigdata.core.domain.task.Stage;
import es.ulpgc.bigdata.core.domain.task.TaskId;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import static es.ulpgc.bigdata.adapters.coordinationhazelcast.Outages.guarded;

/**
 * The coordination contract v2 on Hazelcast (from the {@code Coordination} of Stage 2): the IMap
 * {@code book-state} holds the truth, one {@link BookTask} per book, and two queues hold the work
 * to do. A book waiting for a stage has its id in the queue of that stage.
 *
 * <p>How each transition is atomic:
 * <ul>
 *   <li>It is a compare-and-set, {@code replace(id, expected, next)}: it succeeds only if nobody
 *       changed the entry since it was read. The members compare the serialized bytes, so they
 *       need no class of ours.</li>
 *   <li>A transition into a waiting state also offers the id to that stage's queue, in ONE
 *       transaction ({@link Transactions}). A claim polls the id and claims the book in one
 *       transaction too: if the worker dies before the commit, the id goes back to the queue.</li>
 *   <li>A claim is in force while the entry is in the working state with the claim's task id: a
 *       requeue or a newer claim makes it lost ({@link LeaseLostException}).</li>
 * </ul>
 *
 * <p>A cluster that does not answer is {@link es.ulpgc.bigdata.core.domain.error.StorageUnavailableException}
 * ({@link Outages}), as the port says.
 *
 * <p>Thread-safe: one instance per process, shared by all its workers. Times come from the
 * {@link Clock}, so the leases of every node must use synchronised clocks (NTP, plan §12).
 */
public final class HazelcastWorkCoordinator implements WorkCoordinator {

    /** Books seeded per transaction, and books read per call when publishing. */
    static final int BATCH = 1_000;
    /**
     * Longest poll inside one claim transaction: a longer wait polls again in a new one. A poll of
     * Hazelcast ignores interruption until its time is up (measured: it then returns null with the
     * flag still set), so this is also how long a stopping worker may take to notice.
     */
    static final Duration MAX_POLL = Duration.ofSeconds(1);

    private final HazelcastInstance hazelcast;
    private final IMap<Integer, BookTask> books;
    private final Clock clock;
    private final Duration lease;
    private final int maxAttempts;

    /** What one poll of a claim gave. */
    private record Polled(Optional<Claim> claim, boolean queueWasEmpty) {
        static final Polled EMPTY_QUEUE = new Polled(Optional.empty(), true);
        static final Polled SKIPPED = new Polled(Optional.empty(), false);
    }

    /**
     * @param hazelcast   a member or a client of the cluster, owned by the caller
     * @param lease       LEASE_SECONDS: how long a claim lasts unless renewed
     * @param maxAttempts MAX_ATTEMPTS: failed attempts of a stage before the book is FAILED
     */
    public HazelcastWorkCoordinator(HazelcastInstance hazelcast, Clock clock, Duration lease, int maxAttempts) {
        this.hazelcast = Objects.requireNonNull(hazelcast, "hazelcast");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.lease = Objects.requireNonNull(lease, "lease");
        if (lease.toMillis() <= 0 || maxAttempts < 1) {
            throw new IllegalArgumentException("the lease must be positive and maxAttempts at least 1: "
                    + lease + ", " + maxAttempts);
        }
        this.maxAttempts = maxAttempts;
        this.books = hazelcast.getMap(CoordinationNames.BOOK_STATE);
    }

    @Override
    public int seed(Collection<BookId> ids) {
        List<BookId> distinct = new ArrayList<>(new LinkedHashSet<>(ids));
        int added = 0;
        for (List<BookId> batch : batches(distinct)) {
            List<BookId> unknown = guarded(() -> unknownIn(batch));
            if (!unknown.isEmpty()) {
                added += guarded(() -> Transactions.run(hazelcast, tx -> seedBatch(tx, unknown, now())));
            }
        }
        return added;
    }

    /**
     * The books of a batch that the cluster does not know, in one read: the coordinator seeds at
     * every check (CF-10), and a seed that adds nothing must not write. The transaction still uses
     * {@code putIfAbsent}, for a book seeded meanwhile by another coordinator.
     */
    private List<BookId> unknownIn(List<BookId> batch) {
        Set<Integer> keys = batch.stream().map(BookId::value).collect(Collectors.toSet());
        Set<Integer> known = books.getAll(keys).keySet();
        return batch.stream().filter(id -> !known.contains(id.value())).toList();
    }

    private static int seedBatch(TransactionContext tx, List<BookId> batch, long now) {
        TransactionalMap<Integer, BookTask> map = tx.getMap(CoordinationNames.BOOK_STATE);
        int added = 0;
        for (BookId id : batch) {
            if (map.putIfAbsent(id.value(), BookTask.pending(id, now)) == null) {
                tx.getQueue(CoordinationNames.INGEST_QUEUE).offer(id.value());
                added++;
            }
        }
        return added;
    }

    /**
     * Polls the stage's queue and claims the book, in one transaction. An id whose book is not
     * waiting for this stage (a duplicate, or a book that moved on) is dropped and the next one is
     * tried: the state is the truth, the queue only work to do.
     */
    @Override
    public Optional<Claim> claim(Stage stage, NodeId node, Duration wait) throws InterruptedException {
        Objects.requireNonNull(node, "node");
        long deadline = System.nanoTime() + wait.toNanos();
        while (true) {
            long slice = Math.min(Math.max(deadline - System.nanoTime(), 0), MAX_POLL.toNanos());
            Polled polled = guarded(() -> Transactions.run(hazelcast, tx -> pollAndClaim(tx, stage, node, slice)));
            if (polled.claim().isPresent()) {
                return polled.claim();
            }
            if (Thread.interrupted()) {
                throw new InterruptedException("interrupted while waiting for " + CoordinationNames.queueOf(stage));
            }
            if (polled.queueWasEmpty() && deadline - System.nanoTime() <= 0) {
                return Optional.empty();
            }
        }
    }

    private Polled pollAndClaim(TransactionContext tx, Stage stage, NodeId node, long waitNanos) {
        Integer id;
        try {
            id = tx.<Integer>getQueue(CoordinationNames.queueOf(stage)).poll(waitNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();         // claim() sees it after the commit
            return Polled.EMPTY_QUEUE;
        }
        if (id == null) {
            return Polled.EMPTY_QUEUE;
        }
        TransactionalMap<Integer, BookTask> map = tx.getMap(CoordinationNames.BOOK_STATE);
        BookTask current = map.getForUpdate(id);        // locked until the commit
        if (current == null || current.bookState() != stage.waiting()) {
            return Polled.SKIPPED;                      // leaves the queue with the commit
        }
        long now = now();
        BookTask claimed = current.claimed(stage, node, TaskId.random(), now + lease.toMillis(), now);
        map.set(id, claimed);
        return new Polled(Optional.of(claimed.toClaim(stage)), false);
    }

    @Override
    public Claim renew(Claim claim) {
        return transition(claim, task -> task.renewed(now() + lease.toMillis()))
                .map(renewed -> renewed.toClaim(claim.stage()))
                .orElseThrow(() -> new LeaseLostException(claim));
    }

    @Override
    public void complete(Claim claim) {
        transition(claim, task -> task.completed(claim.stage(), now()))
                .orElseThrow(() -> new LeaseLostException(claim));
    }

    @Override
    public FailOutcome fail(Claim claim, ErrorCode code, String message) {
        return transition(claim, task -> task.failedAttempt(claim.stage(), code, message, maxAttempts, now()))
                .map(HazelcastWorkCoordinator::outcomeOf)
                .orElse(FailOutcome.LEASE_LOST);
    }

    /**
     * Books INGESTING or INDEXING whose lease has expired count a failed attempt, LEASE_EXPIRED:
     * back to their queue or, with no attempts left, FAILED. A book renewed or completed meanwhile
     * is left alone (its compare-and-set fails).
     */
    @Override
    public int requeueExpired() {
        return guarded(this::requeueExpiredNow);
    }

    private int requeueExpiredNow() {
        long now = now();
        Predicate<Integer, BookTask> expired = Predicates.and(
                Predicates.in("state", BookState.INGESTING.name(), BookState.INDEXING.name()),
                Predicates.lessEqual("leaseUntil", now));
        int changed = 0;
        for (BookTask task : books.values(expired)) {
            Stage stage = stageWorkingIn(task.bookState());
            String message = "lease of " + task.owner() + " expired at " + Instant.ofEpochMilli(task.leaseUntil());
            if (write(task, task.failedAttempt(stage, ErrorCode.LEASE_EXPIRED, message, maxAttempts, now))) {
                changed++;
            }
        }
        return changed;
    }

    @Override
    public int markPublished(Collection<BookId> ids) {
        return guarded(() -> markPublishedNow(ids));
    }

    private int markPublishedNow(Collection<BookId> ids) {
        List<BookId> distinct = new ArrayList<>(new HashSet<>(ids));
        int marked = 0;
        for (List<BookId> batch : batches(distinct)) {
            Set<Integer> keys = batch.stream().map(BookId::value).collect(Collectors.toSet());
            for (BookTask task : books.getAll(keys).values()) {
                if (task.bookState() == BookState.INDEXED && write(task, task.published())) {
                    marked++;
                }
            }
        }
        return marked;
    }

    @Override
    public Set<BookId> idsIn(BookState state) {
        return guarded(() -> books.keySet(Predicates.equal("state", state.name())).stream()
                .map(BookId::new)
                .collect(Collectors.toUnmodifiableSet()));
    }

    @Override
    public Optional<BookState> state(BookId book) {
        return guarded(() -> Optional.ofNullable(books.get(book.value())).map(BookTask::bookState));
    }

    /**
     * Applies {@code change} to the book of {@code claim} while the claim is in force. If the
     * entry changes between the read and the write (the owner renewed it meanwhile), it reads it
     * again and retries.
     *
     * @return the new value; empty if the claim is no longer in force
     */
    private Optional<BookTask> transition(Claim claim, UnaryOperator<BookTask> change) {
        return guarded(() -> transitionNow(claim, change));
    }

    private Optional<BookTask> transitionNow(Claim claim, UnaryOperator<BookTask> change) {
        while (true) {
            BookTask current = books.get(claim.bookId().value());
            if (current == null || !current.isHeldBy(claim)) {
                return Optional.empty();
            }
            BookTask next = change.apply(current);
            if (write(current, next)) {
                return Optional.of(next);
            }
        }
    }

    /**
     * Replaces {@code expected} with {@code next} if the entry is still {@code expected}. A book
     * that now waits for a stage is offered to that stage's queue in the same transaction.
     */
    private boolean write(BookTask expected, BookTask next) {
        Optional<Stage> waitingFor = stageWaitingIn(next.bookState());
        if (waitingFor.isEmpty()) {
            return books.replace(next.bookId(), expected, next);
        }
        return Transactions.run(hazelcast, tx -> {
            if (!tx.<Integer, BookTask>getMap(CoordinationNames.BOOK_STATE).replace(next.bookId(), expected, next)) {
                return false;
            }
            tx.getQueue(CoordinationNames.queueOf(waitingFor.get())).offer(next.bookId());
            return true;
        });
    }

    private static FailOutcome outcomeOf(BookTask afterFailure) {
        return afterFailure.bookState() == BookState.FAILED ? FailOutcome.FAILED : FailOutcome.REQUEUED;
    }

    private static Optional<Stage> stageWaitingIn(BookState state) {
        return Arrays.stream(Stage.values()).filter(stage -> stage.waiting() == state).findFirst();
    }

    private static Stage stageWorkingIn(BookState state) {
        return Arrays.stream(Stage.values()).filter(stage -> stage.working() == state).findFirst()
                .orElseThrow(() -> new IllegalStateException("no stage works in " + state));
    }

    private static List<List<BookId>> batches(List<BookId> ids) {
        List<List<BookId>> batches = new ArrayList<>();
        for (int from = 0; from < ids.size(); from += BATCH) {
            batches.add(ids.subList(from, Math.min(from + BATCH, ids.size())));
        }
        return batches;
    }

    private long now() {
        return clock.millis();
    }
}
