package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoException;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;
import org.bson.Document;
import org.bson.conversions.Bson;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.gt;
import static com.mongodb.client.model.Filters.lte;
import static com.mongodb.client.model.Updates.combine;
import static com.mongodb.client.model.Updates.inc;
import static com.mongodb.client.model.Updates.set;

/**
 * The leader leases in MongoDB (ADR 0003): one document per role in the collection
 * {@value #COLLECTION},
 *
 * <pre>
 *   {_id: "PUBLISHER", holder: "lab-pc07", token: 4, until: ISODate(...)}
 * </pre>
 *
 * changed only by conditional single-document updates, so the replica set decides who holds a
 * role and the token only grows, also across restarts of every worker. Writes and reads use the
 * majority: a lease granted by a primary that is then replaced is not lost.
 *
 * <p>Times come from the {@link Clock} of the node (NTP, as the leases of the tasks): a role is
 * held while {@code until > now}. Every MongoDB failure is {@link StorageUnavailableException}:
 * the caller acts as if it did not hold the role.
 */
public final class MongoLeaderLease implements LeaderLease {

    public static final String COLLECTION = "leases";

    private static final String HOLDER = "holder";
    private static final String TOKEN = "token";
    private static final String UNTIL = "until";
    private static final Date EXPIRED = new Date(0);
    private static final FindOneAndUpdateOptions RETURN_UPDATED =
            new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER);

    private final MongoCollection<Document> leases;
    private final Clock clock;
    private final Duration ttl;
    /** The documents of the roles exist: created on the first acquisition, not in the constructor. */
    private volatile boolean rolesCreated;

    /** @param ttl LEADER_LEASE_SECONDS: how long a role is held unless renewed */
    public MongoLeaderLease(MongoDatabase database, Clock clock, Duration ttl) {
        this.leases = Objects.requireNonNull(database, "database").getCollection(COLLECTION)
                .withWriteConcern(WriteConcern.MAJORITY)
                .withReadConcern(ReadConcern.MAJORITY);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ttl = Objects.requireNonNull(ttl, "ttl");
        if (ttl.toMillis() <= 0) {
            throw new IllegalArgumentException("the lease must be positive: " + ttl);
        }
    }

    /**
     * The holder gets its token back and a longer lease; otherwise the role is taken only if it
     * expired, with the token + 1. Two conditional updates: the second never matches a role that
     * someone holds, so at most one node gets it.
     */
    @Override
    public Optional<FencingToken> tryAcquire(LeaseRole role, NodeId node) {
        Instant now = clock.instant();
        Document held = guarded(() -> {
            if (!rolesCreated) {
                createRoles();
                rolesCreated = true;
            }
            Document renewed = renewedForItsHolder(role, node, now);
            return renewed != null ? renewed : takenIfExpired(role, node, now);
        });
        return Optional.ofNullable(held).map(document -> new FencingToken(role, node, document.getLong(TOKEN)));
    }

    /** The role as updated if {@code node} holds it now; null otherwise. */
    private Document renewedForItsHolder(LeaseRole role, NodeId node, Instant now) {
        return leases.findOneAndUpdate(
                and(eq("_id", role.name()), eq(HOLDER, node.value()), gt(UNTIL, Date.from(now))),
                set(UNTIL, Date.from(now.plus(ttl))), RETURN_UPDATED);
    }

    /** The role as updated if its lease had expired and {@code node} took it; null otherwise. */
    private Document takenIfExpired(LeaseRole role, NodeId node, Instant now) {
        return leases.findOneAndUpdate(
                and(eq("_id", role.name()), lte(UNTIL, Date.from(now))),
                combine(set(HOLDER, node.value()), set(UNTIL, Date.from(now.plus(ttl))), inc(TOKEN, 1L)),
                RETURN_UPDATED);
    }

    @Override
    public boolean renew(FencingToken token) {
        Instant now = clock.instant();
        long matched = guarded(() -> leases.updateOne(and(heldBy(token), gt(UNTIL, Date.from(now))),
                set(UNTIL, Date.from(now.plus(ttl)))).getMatchedCount());
        return matched == 1;
    }

    /** Expires the role at once, if this token still holds it: the next holder does not wait. */
    @Override
    public void release(FencingToken token) {
        guarded(() -> leases.updateOne(heldBy(token), combine(set(HOLDER, null), set(UNTIL, EXPIRED))));
    }

    private static Bson heldBy(FencingToken token) {
        return and(eq("_id", token.role().name()), eq(HOLDER, token.holder().value()), eq(TOKEN, token.value()));
    }

    /** Every role has its document from the start, so the updates above never need an upsert. */
    private void createRoles() {
        for (LeaseRole role : LeaseRole.values()) {
            try {
                leases.insertOne(new Document("_id", role.name()).append(HOLDER, null).append(TOKEN, 0L)
                        .append(UNTIL, EXPIRED));
            } catch (MongoWriteException e) {
                if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                    throw e;
                }
                // another node created it first: its token must be kept
            }
        }
    }

    /** The one place where the exceptions of MongoDB become the errors of the port. */
    private static <T> T guarded(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (MongoException e) {
            throw new StorageUnavailableException("leader leases (MongoDB)", e);
        }
    }
}
