package es.ulpgc.bigdata.worker.ops;

import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.adapters.coordinationhazelcast.HazelcastWorkCoordinator;
import es.ulpgc.bigdata.adapters.documentsmongo.MongoDocumentStore;
import es.ulpgc.bigdata.adapters.indexlocal.MongoIndexPublisher;
import es.ulpgc.bigdata.adapters.indexlocal.VersionArtifacts;
import es.ulpgc.bigdata.core.application.integrity.CheckIntegrity;
import es.ulpgc.bigdata.worker.Connections;
import es.ulpgc.bigdata.worker.CoordinationSettings;

import java.time.Clock;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The integrity check (CF-08) of any worker, on the worker's connections, built on its first call:
 * a worker that is never asked opens nothing for it. It only reads: the publisher is used for
 * {@code current()}, so it needs no artifacts.
 */
public final class LazyIntegrity implements Supplier<CheckIntegrity> {

    private final CoordinationSettings coordination;
    private final Connections connections;
    private CheckIntegrity check;

    public LazyIntegrity(CoordinationSettings coordination, Connections connections) {
        this.coordination = Objects.requireNonNull(coordination, "coordination");
        this.connections = Objects.requireNonNull(connections, "connections");
    }

    @Override
    public synchronized CheckIntegrity get() {
        if (check == null) {
            Clock clock = Clock.systemUTC();
            MongoDatabase database = connections.mongo();
            check = new CheckIntegrity(
                    new HazelcastWorkCoordinator(connections.hazelcast(), clock, coordination.lease(),
                            coordination.maxAttempts()),
                    new MongoDocumentStore(database),
                    new MongoIndexPublisher(database, VersionArtifacts.NONE, clock),
                    clock);
        }
        return check;
    }
}
