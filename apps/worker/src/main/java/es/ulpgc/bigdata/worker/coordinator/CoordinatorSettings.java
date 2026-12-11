package es.ulpgc.bigdata.worker.coordinator;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.worker.ConfigException;
import es.ulpgc.bigdata.worker.Env;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The settings of the role {@code coordinator}.
 *
 * @param seed        SEED_BOOKS: the books seeded when a worker is elected, e.g. {@code 1-500,1342};
 *                    empty: it only requeues
 * @param checkEvery  LEASE_CHECK_SECONDS: how often the expired claims are requeued
 * @param leaderLease LEADER_LEASE_SECONDS: how long the COORDINATOR role lasts unless renewed
 */
public record CoordinatorSettings(List<BookId> seed, Duration checkEvery, Duration leaderLease) {

    /** More would be a mistake in SEED_BOOKS: the scale experiment uses 100,000 books. */
    static final int MAX_BOOKS = 1_000_000;

    public CoordinatorSettings {
        seed = List.copyOf(seed);
    }

    public static CoordinatorSettings fromEnv(Map<String, String> env) {
        return new CoordinatorSettings(
                books(Env.text(env, "SEED_BOOKS", "")),
                Duration.ofSeconds(Env.number(env, "LEASE_CHECK_SECONDS", 10, 1, 600)),
                Duration.ofSeconds(Env.number(env, "LEADER_LEASE_SECONDS", 15, 3, 600)));
    }

    /** Ids and ranges separated by commas: {@code 1-500,1342}. */
    static List<BookId> books(String spec) {
        Set<BookId> books = new LinkedHashSet<>();
        for (String part : spec.split(",")) {
            String item = part.strip();
            if (!item.isEmpty()) {
                addItem(books, item);
            }
        }
        return new ArrayList<>(books);
    }

    private static void addItem(Set<BookId> books, String item) {
        try {
            String[] bounds = item.split("-", -1);
            if (bounds.length > 2) {
                throw new IllegalArgumentException(item);
            }
            int from = Integer.parseInt(bounds[0].strip());
            int to = bounds.length == 2 ? Integer.parseInt(bounds[1].strip()) : from;
            if (to < from || (long) books.size() + to - from + 1 > MAX_BOOKS) {
                throw new IllegalArgumentException(item);
            }
            for (int id = from; id <= to; id++) {
                books.add(new BookId(id));
            }
        } catch (IllegalArgumentException e) {      // also NumberFormatException and an invalid BookId
            throw new ConfigException("SEED_BOOKS", "'" + item + "' is not a book id or a range like 1-500"
                    + " (at most " + MAX_BOOKS + " books)");
        }
    }
}
