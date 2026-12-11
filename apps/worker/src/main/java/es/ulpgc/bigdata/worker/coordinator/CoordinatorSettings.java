package es.ulpgc.bigdata.worker.coordinator;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookRanges;
import es.ulpgc.bigdata.worker.ConfigException;
import es.ulpgc.bigdata.worker.Env;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * The settings of the role {@code coordinator}.
 *
 * @param seed        SEED_BOOKS: the books seeded when a worker is elected, e.g. {@code 1-500,1342};
 *                    empty: it only requeues
 * @param checkEvery  LEASE_CHECK_SECONDS: how often the expired claims are requeued
 * @param leaderLease LEADER_LEASE_SECONDS: how long the COORDINATOR role lasts unless renewed
 */
public record CoordinatorSettings(List<BookId> seed, Duration checkEvery, Duration leaderLease) {

    public CoordinatorSettings {
        seed = List.copyOf(seed);
    }

    public static CoordinatorSettings fromEnv(Map<String, String> env) {
        return new CoordinatorSettings(
                books(Env.text(env, "SEED_BOOKS", "")),
                Duration.ofSeconds(Env.number(env, "LEASE_CHECK_SECONDS", 10, 1, 600)),
                Duration.ofSeconds(Env.number(env, "LEADER_LEASE_SECONDS", 15, 3, 600)));
    }

    /** SEED_BOOKS: ids and ranges separated by commas, {@code 1-500,1342}. */
    static List<BookId> books(String spec) {
        try {
            return BookRanges.parse(spec);
        } catch (IllegalArgumentException e) {
            throw new ConfigException("SEED_BOOKS", e.getMessage());
        }
    }
}
