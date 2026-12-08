package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import es.ulpgc.bigdata.core.domain.lease.LeaseRole;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/** The leases in memory: one holder per role, and a counter per role that never goes back. */
public final class InMemoryLeaderLease implements LeaderLease {

    private record Holder(FencingToken token, Instant until) {
    }

    private final Clock clock;
    private final Duration ttl;
    private final Map<LeaseRole, Holder> holders = new EnumMap<>(LeaseRole.class);
    private final Map<LeaseRole, Long> lastToken = new EnumMap<>(LeaseRole.class);

    public InMemoryLeaderLease(Clock clock, Duration ttl) {
        this.clock = clock;
        this.ttl = ttl;
    }

    @Override
    public synchronized Optional<FencingToken> tryAcquire(LeaseRole role, NodeId node) {
        Instant now = clock.instant();
        Holder holder = holders.get(role);
        if (holder != null && holder.until.isAfter(now)) {
            if (!holder.token.holder().equals(node)) {
                return Optional.empty();
            }
            holders.put(role, new Holder(holder.token, now.plus(ttl)));
            return Optional.of(holder.token);
        }
        long value = lastToken.getOrDefault(role, 0L) + 1;
        lastToken.put(role, value);
        FencingToken token = new FencingToken(role, node, value);
        holders.put(role, new Holder(token, now.plus(ttl)));
        return Optional.of(token);
    }

    @Override
    public synchronized boolean renew(FencingToken token) {
        Instant now = clock.instant();
        Holder holder = holders.get(token.role());
        if (holder == null || !holder.token.equals(token) || !holder.until.isAfter(now)) {
            return false;
        }
        holders.put(token.role(), new Holder(token, now.plus(ttl)));
        return true;
    }

    @Override
    public synchronized void release(FencingToken token) {
        Holder holder = holders.get(token.role());
        if (holder != null && holder.token.equals(token)) {
            holders.remove(token.role());
        }
    }
}
