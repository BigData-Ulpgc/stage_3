package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.core.HazelcastInstance;
import es.ulpgc.bigdata.core.application.contract.WorkCoordinatorContract;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;

import java.time.Duration;

/** The contract of the fake against a real cluster: every case starts with the structures empty. */
abstract class HazelcastCoordinatorContract extends WorkCoordinatorContract {

    /** The member or client the coordinator uses. */
    protected abstract HazelcastInstance hazelcast();

    @Override
    protected WorkCoordinator newCoordinator(MutableClock clock, Duration lease, int maxAttempts) {
        hazelcast().getMap(CoordinationNames.BOOK_STATE).clear();
        hazelcast().getQueue(CoordinationNames.INGEST_QUEUE).clear();
        hazelcast().getQueue(CoordinationNames.INDEX_QUEUE).clear();
        return new HazelcastWorkCoordinator(hazelcast(), clock, lease, maxAttempts);
    }
}
