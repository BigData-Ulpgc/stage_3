package es.ulpgc.bigdata.worker;

import java.time.Duration;
import java.util.Map;

/**
 * The settings of the coordination contract v2 (§5, §8), the same for every role that claims.
 *
 * @param lease       LEASE_SECONDS: how long a claim lasts unless renewed
 * @param maxAttempts MAX_ATTEMPTS: failed attempts of a stage before the book is FAILED
 */
public record CoordinationSettings(Duration lease, int maxAttempts) {

    public static CoordinationSettings fromEnv(Map<String, String> env) {
        return new CoordinationSettings(
                Duration.ofSeconds(Env.number(env, "LEASE_SECONDS", 120, 10, 3_600)),
                Env.number(env, "MAX_ATTEMPTS", 3, 1, 20));
    }
}
