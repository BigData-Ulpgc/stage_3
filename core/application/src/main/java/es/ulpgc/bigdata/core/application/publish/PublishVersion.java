package es.ulpgc.bigdata.core.application.publish;

import es.ulpgc.bigdata.core.application.port.IndexPublisher;
import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StaleTokenException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import es.ulpgc.bigdata.core.domain.task.BookState;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * One turn of the publisher (DR-07, FB-2, plan §7.3): make the INDEXED books visible to search as
 * a new immutable version.
 *
 * <ol>
 *   <li>Take or renew the {@code PUBLISHER} lease. Another node holds it: nothing to do.</li>
 *   <li>With a token this instance has not fenced yet (just acquired, or a new acquisition after
 *       losing it), {@link IndexPublisher#fence fence} the store FIRST: from then on the previous
 *       holder cannot publish, even before this one publishes anything (ADR 0001, decision 1).</li>
 *   <li>Publish every INDEXED book. The publisher inserts the manifest of V+1 and moves CURRENT
 *       with a compare-and-set that checks the token; an older token gets
 *       {@link StaleTokenException} and publishes nothing.</li>
 *   <li>Mark those books PUBLISHED, but only after CURRENT points to a version that contains
 *       them.</li>
 * </ol>
 *
 * A crash between 3 and 4 is harmless: the books stay INDEXED, the next turn publishes the same
 * set, the publisher returns the current version unchanged (they are all in it already), and they
 * are marked then. Not thread-safe: one instance per worker, called from one thread.
 */
public final class PublishVersion {

    /** What a turn did, for the worker's log and the node-by-task matrix. */
    public record Turn(Status status, Optional<FencingToken> token, Optional<Manifest> manifest, int marked) {

        public enum Status {
            /** Another node holds the PUBLISHER lease. */
            NOT_LEADER,
            /** No book is INDEXED: nothing to publish. */
            NOTHING_TO_PUBLISH,
            /** CURRENT points to a version with the INDEXED books (new, or already containing them). */
            PUBLISHED,
            /** A newer publisher fenced the store: this token is stale and nothing was published. */
            FENCED_OUT
        }

        public Turn {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(token, "token");
            Objects.requireNonNull(manifest, "manifest");
        }
    }

    private final LeaderLease lease;
    private final IndexPublisher publisher;
    private final WorkCoordinator coordinator;
    private final NodeId node;
    private FencingToken fenced;

    public PublishVersion(LeaderLease lease, IndexPublisher publisher, WorkCoordinator coordinator, NodeId node) {
        this.lease = Objects.requireNonNull(lease, "lease");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
        this.node = Objects.requireNonNull(node, "node");
    }

    public Turn runOnce() {
        Optional<FencingToken> acquired = lease.tryAcquire(LeaseRole.PUBLISHER, node);
        if (acquired.isEmpty()) {
            fenced = null;
            return new Turn(Turn.Status.NOT_LEADER, Optional.empty(), Optional.empty(), 0);
        }
        FencingToken token = acquired.get();
        try {
            if (!token.equals(fenced)) {
                publisher.fence(token);
                fenced = token;
            }
            Set<BookId> indexed = new TreeSet<>(coordinator.idsIn(BookState.INDEXED));
            if (indexed.isEmpty()) {
                return new Turn(Turn.Status.NOTHING_TO_PUBLISH, acquired, Optional.empty(), 0);
            }
            Manifest manifest = publisher.publish(indexed, token);
            indexed.retainAll(manifest.books());          // all of them; never mark one that is not visible
            int marked = coordinator.markPublished(indexed);
            return new Turn(Turn.Status.PUBLISHED, acquired, Optional.of(manifest), marked);
        } catch (StaleTokenException e) {
            fenced = null;
            lease.release(token);                         // no-op if the lease already moved on
            return new Turn(Turn.Status.FENCED_OUT, acquired, Optional.empty(), 0);
        }
    }
}
