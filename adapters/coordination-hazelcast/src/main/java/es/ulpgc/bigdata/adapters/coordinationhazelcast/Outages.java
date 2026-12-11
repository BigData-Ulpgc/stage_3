package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.client.HazelcastClientNotActiveException;
import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.core.HazelcastException;
import com.hazelcast.core.HazelcastInstanceNotActiveException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;

import java.util.function.Supplier;

/**
 * The one place where a Hazelcast cluster that does not answer becomes the port's
 * {@link StorageUnavailableException} (coordination contract §5: an outage, not counted as an
 * attempt). Only Hazelcast's own exceptions: a bug that throws something else stays a bug.
 */
final class Outages {

    static final String STORE = "coordination (Hazelcast)";

    private Outages() {
    }

    static <T> T guarded(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (HazelcastException | HazelcastInstanceNotActiveException | HazelcastClientNotActiveException
                 | HazelcastClientOfflineException e) {
            throw new StorageUnavailableException(STORE, e);
        }
    }
}
