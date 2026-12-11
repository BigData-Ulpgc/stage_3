package es.ulpgc.bigdata.core.domain.lease;

import es.ulpgc.bigdata.core.domain.cluster.NodeId;

import java.util.Objects;

/**
 * Proof of holding a lease (FB-2, plan §7.2). Every acquisition of a role gives a value higher
 * than all the previous ones for that role, so a store that remembers the highest value it has
 * seen can reject the writes of a holder whose lease expired without it noticing (a long GC
 * pause, a network partition). Holding the lease is not enough: every write carries the token.
 */
public record FencingToken(LeaseRole role, NodeId holder, long value) {

    public FencingToken {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(holder, "holder");
        if (value < 1) {
            throw new IllegalArgumentException("token values start at 1: " + value);
        }
    }

    /** Was this token issued after {@code other}, for the same role? */
    public boolean isNewerThan(FencingToken other) {
        requireSameRole(other);
        return value > other.value;
    }

    public void requireRole(LeaseRole expected) {
        if (role != expected) {
            throw new IllegalArgumentException("a " + expected + " token is needed, got " + this);
        }
    }

    private void requireSameRole(FencingToken other) {
        if (other.role != role) {
            throw new IllegalArgumentException("tokens of different roles: " + this + ", " + other);
        }
    }

    @Override
    public String toString() {
        return role + "#" + value + "@" + holder;
    }
}
