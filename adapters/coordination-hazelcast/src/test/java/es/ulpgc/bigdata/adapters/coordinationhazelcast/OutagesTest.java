package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.hazelcast.core.HazelcastException;
import com.hazelcast.core.HazelcastInstanceNotActiveException;
import com.hazelcast.nio.serialization.HazelcastSerializationException;
import com.hazelcast.query.QueryException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import org.junit.jupiter.api.Test;

import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OutagesTest {

    @Test
    void aClusterThatDoesNotAnswerIsAnOutage() {
        for (RuntimeException down : new RuntimeException[] {new HazelcastException("no member"),
                new HazelcastInstanceNotActiveException()}) {
            StorageUnavailableException e = assertThrows(StorageUnavailableException.class,
                    () -> Outages.guarded(throwing(down)));
            assertSame(down, e.getCause());
        }
    }

    @Test
    void whatOnlyCodeCanCauseStaysABug() {
        for (RuntimeException bug : new RuntimeException[] {new HazelcastSerializationException("no class BookTask"),
                new QueryException("no attribute leaseUntil"), new IllegalStateException("ours")}) {
            assertSame(bug, assertThrows(RuntimeException.class, () -> Outages.guarded(throwing(bug))));
        }
    }

    @Test
    void anAnswerPassesThrough() {
        assertEquals("ok", Outages.guarded(() -> "ok"));
    }

    private static Supplier<String> throwing(RuntimeException e) {
        return () -> {
            throw e;
        };
    }
}
