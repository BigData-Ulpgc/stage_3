package es.ulpgc.bigdata.core.application.coordinate;

import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * One turn of the role coordinator. Every worker with the role runs it periodically (more often
 * than the lease expires); only the holder of the COORDINATOR lease acts:
 *
 * <ul>
 *   <li>each turn asks for the lease: the holder gets it renewed, the others get nothing;</li>
 *   <li>at once when elected, and then every {@code checkEvery}, it seeds the books and requeues
 *       the claims whose lease expired. A check that fails is retried on the next turn.</li>
 * </ul>
 *
 * Seeding at every check, not only when elected, is what brings back the books of a cluster that
 * lost its state (every Hazelcast member at once, CF-10): seeding adds only the books the cluster
 * does not know, which go through the pipeline again. Their documents are already ready, and
 * publishing them changes nothing, since they are already in the current version.
 *
 * A holder that is not renewed in time loses the role to another worker: its next turn says so
 * and it stops acting. Two coordinators overlapping for a moment do no harm (ADR 0003): seeding
 * and requeueing are decided by compare-and-set in the cluster.
 *
 * <p>Not thread-safe: one thread runs the turns.
 */
public final class CoordinateCluster {

    /** What one turn did, for the worker's log. */
    public record Turn(Status status, Optional<FencingToken> token, int seeded, int requeued) {

        public enum Status {
            /** Another worker holds the role. */
            FOLLOWER,
            /** It has just taken the role (first time, or with a new token). */
            ELECTED,
            /** It still holds the role. */
            LEADER,
            /** It held the role and has lost it: it does nothing until elected again. */
            DEPOSED
        }

        public Turn {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(token, "token");
        }
    }

    private final LeaderLease leases;
    private final WorkCoordinator coordinator;
    private final Supplier<? extends Collection<BookId>> books;
    private final NodeId node;
    private final Clock clock;
    private final Duration checkEvery;

    /** What one check did. */
    private record Check(int seeded, int requeued) {
        static final Check NOT_DUE = new Check(0, 0);
    }

    private FencingToken held;
    private Instant nextCheck = Instant.MIN;

    /**
     * @param books      the books to seed (read again on each check)
     * @param checkEvery LEASE_CHECK_SECONDS: how often the books are seeded and the expired claims requeued
     */
    public CoordinateCluster(LeaderLease leases, WorkCoordinator coordinator, Supplier<? extends Collection<BookId>> books,
                             NodeId node, Clock clock, Duration checkEvery) {
        this.leases = Objects.requireNonNull(leases, "leases");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.books = Objects.requireNonNull(books, "books");
        this.node = Objects.requireNonNull(node, "node");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.checkEvery = Objects.requireNonNull(checkEvery, "checkEvery");
    }

    public Turn runOnce() {
        Optional<FencingToken> token = leases.tryAcquire(LeaseRole.COORDINATOR, node);
        if (token.isEmpty()) {
            boolean wasLeader = held != null;
            held = null;
            return new Turn(wasLeader ? Turn.Status.DEPOSED : Turn.Status.FOLLOWER, Optional.empty(), 0, 0);
        }
        boolean elected = !token.get().equals(held);
        if (elected) {
            held = token.get();
            nextCheck = Instant.MIN;                    // a new holder checks at once
        }
        Check check = checkIfDue();
        return new Turn(elected ? Turn.Status.ELECTED : Turn.Status.LEADER, token, check.seeded(), check.requeued());
    }

    /** Orderly stop: gives the role up, so another worker takes it without waiting for the lease. */
    public void stepDown() {
        if (held != null) {
            leases.release(held);
            held = null;
        }
    }

    private Check checkIfDue() {
        Instant now = clock.instant();
        if (now.isBefore(nextCheck)) {
            return Check.NOT_DUE;
        }
        Check check = new Check(coordinator.seed(books.get()), coordinator.requeueExpired());
        nextCheck = now.plus(checkEvery);              // only once it went through: a failure is retried next turn
        return check;
    }
}
