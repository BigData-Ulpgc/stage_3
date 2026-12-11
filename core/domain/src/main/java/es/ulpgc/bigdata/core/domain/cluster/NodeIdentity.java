package es.ulpgc.bigdata.core.domain.cluster;

import java.util.Objects;

/**
 * Who this worker is and on which machine it runs. Read once at start-up (apps/worker) and passed
 * to the adapters that need it: the registry announces {@code host}, the publisher signs the
 * manifest with {@code id}. The node-by-task matrix reports both, because the statement (§2.1)
 * asks for the worker identity AND the physical host.
 */
public record NodeIdentity(NodeId id, String host) {

    public NodeIdentity {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(host, "host");
        if (host.isBlank()) {
            throw new IllegalArgumentException("host is blank");
        }
    }
}
