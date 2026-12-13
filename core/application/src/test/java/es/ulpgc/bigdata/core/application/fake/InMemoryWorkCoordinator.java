package es.ulpgc.bigdata.core.application.fake;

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
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * The coordination in memory, with the same rules as the contract: the state is the truth and
 * the queues are work to do (a queued id whose state moved on is skipped).
 */
public final class InMemoryWorkCoordinator implements WorkCoordinator {

    private static final class Task {
        BookState state = BookState.PENDING;
        int attempts;          // claims of the current stage so far
        Claim claim;           // the current claim, while in a working state
    }

    private final Clock clock;
    private final Duration lease;
    private final int maxAttempts;
    private final Map<BookId, Task> tasks = new HashMap<>();
    private final Map<Stage, BlockingQueue<BookId>> queues = new EnumMap<>(Stage.class);

    public InMemoryWorkCoordinator(Clock clock, Duration lease, int maxAttempts) {
        this.clock = clock;
        this.lease = lease;
        this.maxAttempts = maxAttempts;
        for (Stage stage : Stage.values()) {
            queues.put(stage, new LinkedBlockingQueue<>());
        }
    }

    @Override
    public synchronized int seed(Collection<BookId> books) {
        int added = 0;
        for (BookId id : books) {
            if (!tasks.containsKey(id)) {
                tasks.put(id, new Task());
                queues.get(Stage.INGESTION).add(id);
                added++;
            }
        }
        return added;
    }

    @Override
    public Optional<Claim> claim(Stage stage, NodeId node, Duration wait) throws InterruptedException {
        long deadline = System.nanoTime() + wait.toNanos();
        while (true) {
            long left = Math.max(0, deadline - System.nanoTime());
            BookId id = queues.get(stage).poll(left, TimeUnit.NANOSECONDS);
            if (id == null) {
                return Optional.empty();
            }
            synchronized (this) {
                Task task = tasks.get(id);
                if (task != null && task.state == stage.waiting()) {
                    task.attempts++;
                    task.state = stage.working();
                    task.claim = new Claim(id, stage, TaskId.random(), node, clock.instant().plus(lease),
                            task.attempts);
                    return Optional.of(task.claim);
                }
                // a duplicate in the queue, or a book that moved on: skip it
            }
        }
    }

    @Override
    public synchronized Claim renew(Claim claim) {
        Task task = current(claim);
        task.claim = new Claim(claim.bookId(), claim.stage(), claim.taskId(), claim.owner(),
                clock.instant().plus(lease), claim.attempt());
        return task.claim;
    }

    @Override
    public synchronized void complete(Claim claim) {
        Task task = current(claim);
        task.state = claim.stage().done();
        task.claim = null;
        task.attempts = 0;
        if (claim.stage() == Stage.INGESTION) {
            queues.get(Stage.INDEXING).add(claim.bookId());
        }
    }

    @Override
    public synchronized FailOutcome fail(Claim claim, ErrorCode code, String message) {
        Task task = tasks.get(claim.bookId());
        if (!isCurrent(task, claim)) {
            return FailOutcome.LEASE_LOST;
        }
        if (code.kind() == ErrorCode.Kind.PERMANENT) {
            return failForGood(task);
        }
        if (code.kind() == ErrorCode.Kind.OUTAGE) {
            task.attempts--;               // the book did nothing wrong: the attempt does not count
            return requeue(claim.bookId(), task, claim.stage());
        }
        return task.attempts >= maxAttempts ? failForGood(task) : requeue(claim.bookId(), task, claim.stage());
    }

    @Override
    public synchronized int requeueExpired() {
        int changed = 0;
        for (Map.Entry<BookId, Task> e : tasks.entrySet()) {
            Task task = e.getValue();
            if (task.claim != null && !task.claim.leaseUntil().isAfter(clock.instant())) {
                Stage stage = task.claim.stage();
                if (task.attempts >= maxAttempts) {
                    failForGood(task);
                } else {
                    requeue(e.getKey(), task, stage);
                }
                changed++;
            }
        }
        return changed;
    }

    @Override
    public synchronized int markPublished(Collection<BookId> books) {
        int marked = 0;
        for (BookId id : books) {
            Task task = tasks.get(id);
            if (task != null && task.state == BookState.INDEXED) {
                task.state = BookState.PUBLISHED;
                marked++;
            }
        }
        return marked;
    }

    @Override
    public synchronized Set<BookId> idsIn(BookState state) {
        return tasks.entrySet().stream().filter(e -> e.getValue().state == state).map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public synchronized Optional<BookState> state(BookId book) {
        return Optional.ofNullable(tasks.get(book)).map(t -> t.state);
    }

    private Task current(Claim claim) {
        Task task = tasks.get(claim.bookId());
        if (!isCurrent(task, claim)) {
            throw new LeaseLostException(claim);
        }
        return task;
    }

    private static boolean isCurrent(Task task, Claim claim) {
        return task != null && task.claim != null && task.claim.taskId().equals(claim.taskId());
    }

    private FailOutcome requeue(BookId id, Task task, Stage stage) {
        task.state = stage.waiting();
        task.claim = null;
        queues.get(stage).add(id);
        return FailOutcome.REQUEUED;
    }

    private static FailOutcome failForGood(Task task) {
        task.state = BookState.FAILED;
        task.claim = null;
        return FailOutcome.FAILED;
    }
}
