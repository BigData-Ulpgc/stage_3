package es.ulpgc.bigdata.core.application.port;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.LeaseLostException;
import es.ulpgc.bigdata.core.domain.task.BookState;
import es.ulpgc.bigdata.core.domain.task.Claim;
import es.ulpgc.bigdata.core.domain.task.ErrorCode;
import es.ulpgc.bigdata.core.domain.task.FailOutcome;
import es.ulpgc.bigdata.core.domain.task.Stage;

import java.time.Duration;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;

/**
 * Who does what (coordination contract v2, plan §7.2). Owner: Carlos (CF-01, CF-03). Adapter:
 * coordination-hazelcast. The lease length and MAX_ATTEMPTS are settings of the adapter.
 *
 * <p>The state of a book is the truth; the queues are only work to do. Every transition is
 * atomic and names the node and the task id, so the node-by-task matrix can be built from the
 * logs. A worker that dies keeps its claims until their lease expires; then the coordinator
 * requeues them ({@link #requeueExpired()}) and any worker takes them.
 */
public interface WorkCoordinator {

    /**
     * Adds books to the pipeline, as PENDING, and queues them for ingestion. Books it already
     * knows (in any state) are left alone, so seeding twice duplicates nothing.
     *
     * @return how many books were new
     */
    int seed(Collection<BookId> books);

    /**
     * Takes the next book waiting in {@code stage}, moving it to the stage's working state with
     * a new task id and a lease. Waits up to {@code wait} for one to arrive.
     *
     * @return empty if no book arrived in time
     */
    Optional<Claim> claim(Stage stage, NodeId node, Duration wait) throws InterruptedException;

    /**
     * Extends the lease of a claim that is still current (long downloads, big batches).
     *
     * @return the claim with its new leaseUntil
     * @throws LeaseLostException the claim is no longer current
     */
    Claim renew(Claim claim);

    /**
     * The stage is done: the book moves to the stage's done state and, after ingestion, is queued
     * for indexing. Call it only once the result is persistent.
     *
     * @throws LeaseLostException the claim is no longer current: the work must not count
     */
    void complete(Claim claim);

    /**
     * The stage failed. A PERMANENT error fails the book; a TRANSIENT one requeues it until
     * MAX_ATTEMPTS, then fails it; an OUTAGE requeues it without counting the attempt.
     */
    FailOutcome fail(Claim claim, ErrorCode code, String message);

    /**
     * Requeues every book whose lease expired (the coordinator calls it periodically). A requeued
     * book counts one more attempt; past MAX_ATTEMPTS it is FAILED instead.
     *
     * @return how many books were requeued or failed
     */
    int requeueExpired();

    /** Marks INDEXED books as PUBLISHED once CURRENT points to a version that contains them. */
    int markPublished(Collection<BookId> books);

    /** The books in a state (the publisher asks for INDEXED). */
    Set<BookId> idsIn(BookState state);

    /** The state of a book, empty if the cluster does not know it. */
    Optional<BookState> state(BookId book);
}
