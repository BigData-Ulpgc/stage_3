package es.ulpgc.bigdata.worker.index;

import es.ulpgc.bigdata.worker.ConfigException;

import java.time.Duration;
import java.util.Map;

/**
 * Settings of the index role and of the publisher loop (plan §4.5, owner Daniel R.). The names of
 * the coordination ones are those of the coordination contract §8.
 *
 * <pre>
 *   INDEX_THREADS           2      indexer loops in this worker, each one claiming its own batches
 *   INDEX_BATCH_SIZE        10     the most books written in one IndexBatch
 *   INDEX_CLAIM_WAIT_MS     1000   how long a loop waits for the first book of a batch
 *   INDEX_WRITE_TIMEOUT_S   30     design B: how long a batch waits for the Hazelcast members
 *   LEASE_SECONDS           120    how long a claimed book is this worker's
 *   MAX_ATTEMPTS            3      attempts of a book before FAILED
 *   PUBLISHER_LEASE_SECONDS 15     the PUBLISHER lease, renewed on every turn; apart from the
 *                                  COORDINATOR one (LEADER_LEASE_SECONDS), so that a long build of
 *                                  design A does not slow down replacing a dead coordinator
 *   PUBLISH_INTERVAL_MS     2000   time between two turns of the publisher
 * </pre>
 */
public record IndexSettings(int threads, int batchSize, Duration claimWait, Duration writeTimeout,
                            Duration taskLease, int maxAttempts, Duration leaderLease,
                            Duration publishInterval) {

    public IndexSettings {
        if (!publishInterval.minus(leaderLease.dividedBy(2)).isNegative()) {
            throw new ConfigException("PUBLISH_INTERVAL_MS", "must be less than half of PUBLISHER_LEASE_SECONDS ("
                    + leaderLease.toMillis() + " ms), or the publisher loses its lease between two turns");
        }
    }

    public static IndexSettings fromEnv(Map<String, String> env) {
        return new IndexSettings(
                number(env, "INDEX_THREADS", 2, 1, 64),
                number(env, "INDEX_BATCH_SIZE", 10, 1, 1_000),
                Duration.ofMillis(number(env, "INDEX_CLAIM_WAIT_MS", 1_000, 10, 60_000)),
                Duration.ofSeconds(number(env, "INDEX_WRITE_TIMEOUT_S", 30, 1, 600)),
                Duration.ofSeconds(number(env, "LEASE_SECONDS", 120, 5, 3_600)),
                number(env, "MAX_ATTEMPTS", 3, 1, 20),
                Duration.ofSeconds(number(env, "PUBLISHER_LEASE_SECONDS", 15, 3, 600)),
                Duration.ofMillis(number(env, "PUBLISH_INTERVAL_MS", 2_000, 100, 300_000)));
    }

    private static int number(Map<String, String> env, String name, int byDefault, int min, int max) {
        String value = env.get(name);
        if (value == null || value.isBlank()) {
            return byDefault;
        }
        try {
            int n = Integer.parseInt(value.trim());
            if (n >= min && n <= max) {
                return n;
            }
        } catch (NumberFormatException e) {
            // the same message
        }
        throw new ConfigException(name, "'" + value.trim() + "' is not an integer from " + min + " to " + max);
    }
}
