package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The readiness rules of GET /health/ready (api/worker-openapi.yaml), for both designs. Ready is:
 * <ol>
 *   <li>a version is loaded, and it is the current one, or a newer one exists for less than
 *       {@code grace} (without it, every publication would empty the pool);</li>
 *   <li>CURRENT was read less than {@code grace} ago: after that nobody knows if this worker is
 *       up to date. It covers the election of a new MongoDB primary (about 10 s);</li>
 *   <li>design B: the Hazelcast cluster has its quorum and lost nothing.</li>
 * </ol>
 * Never: partition migrations or the length of the queues. They change on every worker at once
 * when a node fails, and would empty the pool exactly during a fault.
 */
public final class ReadinessCheck {

    private final IndexReader reader;
    private final SnapshotRefresher refresher;
    private final Optional<Supplier<Optional<String>>> cluster;
    private final Duration grace;
    private final Clock clock;

    /** @param cluster design B only: what is wrong with the Hazelcast cluster, if anything */
    public ReadinessCheck(IndexReader reader, SnapshotRefresher refresher,
                          Optional<Supplier<Optional<String>>> cluster, Duration grace, Clock clock) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.refresher = Objects.requireNonNull(refresher, "refresher");
        this.cluster = Objects.requireNonNull(cluster, "cluster");
        this.grace = Objects.requireNonNull(grace, "grace");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Cheap and without network: it is asked every second or two. */
    public Readiness evaluate() {
        SnapshotRefresher.Status status = refresher.status();
        Optional<IndexSnapshot> snapshot = reader.current();
        Instant now = clock.instant();
        List<String> reasons = new ArrayList<>();
        Map<String, String> checks = new LinkedHashMap<>();

        boolean confirmed = status.confirmedAt() != null && !expired(status.confirmedAt(), now);
        checks.put("mongodb", confirmed ? "ok" : "unavailable");
        if (!confirmed) {
            reasons.add("the current index version is unknown: " + (status.storeError() != null
                    ? status.storeError() : "not read in the last " + grace.toSeconds() + " s"));
        }

        Optional<String> clusterProblem = cluster.flatMap(Supplier::get);
        checks.put("hazelcast", cluster.isEmpty() ? "not_used" : clusterProblem.isEmpty() ? "ok" : "unavailable");
        clusterProblem.ifPresent(reasons::add);

        String loadError = status.loadError() == null ? "" : " (" + status.loadError() + ")";
        if (snapshot.isEmpty()) {
            checks.put("index", status.currentVersion() == null ? "none" : "loading");
            reasons.add((status.currentVersion() == null ? "no index version loaded"
                    : "index version " + status.currentVersion() + " not loaded yet") + loadError);
        } else if (status.behindSince() != null && expired(status.behindSince(), now)) {
            checks.put("index", "stale");
            reasons.add("serving index version " + snapshot.get().version() + " but the current one is "
                    + status.currentVersion() + loadError);
        } else {
            checks.put("index", status.behindSince() == null ? "ok" : "loading");
        }
        return new Readiness(reasons, snapshot.map(IndexSnapshot::version).orElse(null), status.currentVersion(),
                snapshot.map(IndexSnapshot::booksDigest).orElse(null),
                snapshot.map(IndexSnapshot::bookCount).orElse(null), checks);
    }

    private boolean expired(Instant since, Instant now) {
        return Duration.between(since, now).compareTo(grace) > 0;
    }
}
