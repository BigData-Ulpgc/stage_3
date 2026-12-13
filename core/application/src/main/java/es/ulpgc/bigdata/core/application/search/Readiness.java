package es.ulpgc.bigdata.core.application.search;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Can this worker serve searches now, and if not, why (ReadyStatus of api/worker-openapi.yaml).
 * The version fields are null when there is no version loaded, or none was ever seen.
 */
public record Readiness(List<String> reasons, Long indexVersion, Long currentVersion, String snapshotDigest,
                        Integer books, Map<String, String> checks) {

    public Readiness {
        reasons = List.copyOf(reasons);
        checks = Map.copyOf(Objects.requireNonNull(checks, "checks"));
    }

    /** A worker without the search role is never ready: nothing to route to it. */
    public static Readiness notSearch() {
        return new Readiness(List.of("no search role"), null, null, null, null,
                Map.of("mongodb", "not_used", "hazelcast", "not_used", "index", "none"));
    }

    public boolean ready() {
        return reasons.isEmpty();
    }
}
