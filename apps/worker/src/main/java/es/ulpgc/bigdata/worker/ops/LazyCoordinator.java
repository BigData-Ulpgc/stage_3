package es.ulpgc.bigdata.worker.ops;

import es.ulpgc.bigdata.adapters.coordinationhazelcast.HazelcastWorkCoordinator;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.worker.Connections;
import es.ulpgc.bigdata.worker.CoordinationSettings;

import java.time.Clock;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The coordinator of {@code POST /ops/jobs}, on the worker's own connection to Hazelcast, built on
 * its first call: a worker that is never asked to seed opens nothing for it. As in
 * {@link LazyIntegrity}, a failed connection is not kept, so the next request tries again.
 */
public final class LazyCoordinator implements Supplier<WorkCoordinator> {

    private final CoordinationSettings coordination;
    private final Connections connections;
    private WorkCoordinator coordinator;

    public LazyCoordinator(CoordinationSettings coordination, Connections connections) {
        this.coordination = Objects.requireNonNull(coordination, "coordination");
        this.connections = Objects.requireNonNull(connections, "connections");
    }

    @Override
    public synchronized WorkCoordinator get() {
        if (coordinator == null) {
            coordinator = new HazelcastWorkCoordinator(connections.hazelcast(), Clock.systemUTC(),
                    coordination.lease(), coordination.maxAttempts());
        }
        return coordinator;
    }
}
