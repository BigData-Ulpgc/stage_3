package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.client.HazelcastClientNotActiveException;
import com.hazelcast.client.HazelcastClientOfflineException;
import com.hazelcast.core.HazelcastException;
import com.hazelcast.core.HazelcastInstanceNotActiveException;
import com.hazelcast.nio.serialization.HazelcastSerializationException;
import com.hazelcast.query.QueryException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;

import java.util.function.Supplier;

/**
 * The one place where a Hazelcast cluster that does not answer becomes the port's
 * {@link StorageUnavailableException} (coordination contract §5: an outage, not counted as an
 * attempt). Only Hazelcast's own exceptions: a bug that throws something else stays a bug.
 *
 * <p>Two of Hazelcast's own are bugs too, and stay so: a class or a format a member cannot read
 * (serialization) and a query it cannot run. Taken for an outage they would be retried forever
 * without counting, and the bug would look like Hazelcast down.
 */
final class Outages {

    static final String STORE = "coordination (Hazelcast)";

    private Outages() {
    }

    static <T> T guarded(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (HazelcastSerializationException | QueryException bug) {
            throw bug;
        } catch (HazelcastException | HazelcastInstanceNotActiveException | HazelcastClientNotActiveException
                 | HazelcastClientOfflineException e) {
            throw new StorageUnavailableException(STORE, e);
        }
    }
}
