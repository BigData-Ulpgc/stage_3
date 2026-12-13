package es.ulpgc.bigdata.worker.index;

import es.ulpgc.bigdata.worker.ConfigException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IndexSettingsTest {

    @Test
    void theDefaultsAreThoseOfTheContract() {
        IndexSettings settings = IndexSettings.fromEnv(Map.of());

        assertEquals(new IndexSettings(2, 10, Duration.ofSeconds(1), Duration.ofSeconds(30), Duration.ofSeconds(120),
                3, Duration.ofSeconds(15), Duration.ofSeconds(2)), settings);
    }

    @Test
    void everyVariableIsRead() {
        IndexSettings settings = IndexSettings.fromEnv(Map.of("INDEX_THREADS", "4", "INDEX_BATCH_SIZE", " 50 ",
                "INDEX_CLAIM_WAIT_MS", "500", "INDEX_WRITE_TIMEOUT_S", "10", "LEASE_SECONDS", "60",
                "MAX_ATTEMPTS", "5", "PUBLISHER_LEASE_SECONDS", "30", "PUBLISH_INTERVAL_MS", "5000"));

        assertEquals(new IndexSettings(4, 50, Duration.ofMillis(500), Duration.ofSeconds(10), Duration.ofSeconds(60),
                5, Duration.ofSeconds(30), Duration.ofSeconds(5)), settings);
    }

    @Test
    void aWrongValueNamesItsVariable() {
        assertEquals("INDEX_BATCH_SIZE", assertThrows(ConfigException.class,
                () -> IndexSettings.fromEnv(Map.of("INDEX_BATCH_SIZE", "0"))).variable());
        assertEquals("INDEX_THREADS", assertThrows(ConfigException.class,
                () -> IndexSettings.fromEnv(Map.of("INDEX_THREADS", "two"))).variable());
    }

    @Test
    void thePublisherMustTakeTurnsWellWithinItsLease() {
        assertEquals("PUBLISH_INTERVAL_MS", assertThrows(ConfigException.class, () -> IndexSettings.fromEnv(
                Map.of("PUBLISHER_LEASE_SECONDS", "10", "PUBLISH_INTERVAL_MS", "5000"))).variable());
    }

    @Test
    void theCoordinatorLeaseDoesNotChangeThePublisherOne() {
        assertEquals(Duration.ofSeconds(15), IndexSettings.fromEnv(Map.of("LEADER_LEASE_SECONDS", "60")).leaderLease());
    }
}
