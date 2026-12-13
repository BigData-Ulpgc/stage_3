package es.ulpgc.bigdata.adapters.inqueue;

import es.ulpgc.bigdata.core.application.ingest.IngestFromQueue;
import es.ulpgc.bigdata.core.application.ingest.IngestFromQueue.Turn;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The role {@code ingest}: threads that take turns of {@link IngestFromQueue} until the worker
 * stops. Each turn that handled a book is one log line with its stage, book, task and node
 * (coordination contract v2, principle 3), the evidence of the node-by-task matrix.
 *
 * <p>While a store is down the thread waits with a growing pause ({@link OutageBackoff}). Stopping
 * lets each thread finish the book it holds for {@link #STOP_GRACE}, then interrupts it: a book
 * left half done stays claimed until its lease expires and is ingested again.
 */
public final class IngestionLoop implements AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(IngestionLoop.class);
    static final Duration STOP_GRACE = Duration.ofSeconds(5);

    private final IngestFromQueue turns;
    private final int threads;
    private final OutageBackoff.Sleeper sleeper;
    private final List<Thread> consumers = new ArrayList<>();
    private volatile boolean stopping;

    /** @param threads how many books this worker ingests at the same time */
    public IngestionLoop(IngestFromQueue turns, int threads) {
        this(turns, threads, pause -> Thread.sleep(pause.toMillis()));
    }

    IngestionLoop(IngestFromQueue turns, int threads, OutageBackoff.Sleeper sleeper) {
        this.turns = Objects.requireNonNull(turns, "turns");
        if (threads < 1) {
            throw new IllegalArgumentException("at least one thread: " + threads);
        }
        this.threads = threads;
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    public synchronized void start() {
        if (!consumers.isEmpty()) {
            throw new IllegalStateException("already started");
        }
        for (int i = 1; i <= threads; i++) {
            Thread consumer = new Thread(this::consume, "ingest-" + i);
            consumers.add(consumer);
            consumer.start();
        }
    }

    /** True while any thread still runs. */
    synchronized boolean isRunning() {
        return consumers.stream().anyMatch(Thread::isAlive);
    }

    private void consume() {
        OutageBackoff backoff = new OutageBackoff(sleeper);
        try {
            while (!stopping) {
                if (takeTurn()) {
                    backoff.reset();
                } else {
                    backoff.pause();
                }
            }
        } catch (InterruptedException e) {
            // stopping: the thread ends
        }
    }

    /** @return false when a store is down and the thread must pause before its next claim */
    private boolean takeTurn() throws InterruptedException {
        try {
            Turn turn = turns.runOnce();
            turn.claim().ifPresent(claim -> log(turn, claim));
            return turn.error().map(code -> code.kind() != ErrorCode.Kind.OUTAGE).orElse(true);
        } catch (StorageUnavailableException e) {
            LOG.warn("ingest: {}; pausing before the next claim", e.getMessage());
            return false;
        } catch (RuntimeException e) {
            LOG.error("ingest: a turn failed unexpectedly; pausing before the next claim", e);
            return false;
        }
    }

    private static void log(Turn turn, Claim claim) {
        Level level = turn.status() == Turn.Status.COMPLETED ? Level.INFO : Level.WARN;
        LOG.atLevel(level).log("transition stage={} book={} task={} node={} attempt={} status={} error={}",
                claim.stage(), claim.bookId(), claim.taskId(), claim.owner(), claim.attempt(), turn.status(),
                turn.error().map(ErrorCode::name).orElse("-"));
    }

    @Override
    public void close() {
        stopping = true;
        List<Thread> started;
        synchronized (this) {
            started = List.copyOf(consumers);
        }
        joinAll(started, STOP_GRACE);
        started.forEach(Thread::interrupt);
        joinAll(started, Duration.ofSeconds(2));
    }

    private static void joinAll(List<Thread> threads, Duration patience) {
        long deadline = System.nanoTime() + patience.toNanos();
        for (Thread thread : threads) {
            long left = Math.max(1, (deadline - System.nanoTime()) / 1_000_000);
            try {
                thread.join(left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
