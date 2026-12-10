package es.ulpgc.bigdata.adapters.http;

import es.ulpgc.bigdata.core.application.search.Readiness;
import es.ulpgc.bigdata.core.domain.cluster.NodeIdentity;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * {@code GET /health/live} and {@code GET /health/ready} of api/worker-openapi.yaml (DP-06). The
 * gateway does not publish them: Consul checks them.
 */
public final class HealthRoutes {

    private final NodeIdentity self;
    private final List<String> roles;
    private final String design;
    private final Instant startedAt;
    private final Supplier<Readiness> readiness;

    /** @param readiness called on every request; {@code Readiness::notSearch} without the search role */
    public HealthRoutes(NodeIdentity self, List<String> roles, String design, Instant startedAt,
                        Supplier<Readiness> readiness) {
        this.self = Objects.requireNonNull(self, "self");
        this.roles = List.copyOf(roles);
        this.design = Objects.requireNonNull(design, "design");
        this.startedAt = Objects.requireNonNull(startedAt, "startedAt");
        this.readiness = Objects.requireNonNull(readiness, "readiness");
    }

    public void register(Javalin app) {
        app.get("/health/live", this::live);
        app.get("/health/ready", this::ready);
    }

    /** The process answers: it touches no store. */
    private void live(Context ctx) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("node_id", self.id().value());
        body.put("host", self.host());
        body.put("roles", roles);
        body.put("design", design);
        body.put("status", "up");
        body.put("started_at", startedAt.toString());
        ctx.json(body);
    }

    private void ready(Context ctx) {
        Readiness now = readiness.get();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("node_id", self.id().value());
        body.put("design", design);
        body.put("ready", now.ready());
        body.put("reasons", now.reasons());
        body.put("index_version", now.indexVersion());
        body.put("current_version", now.currentVersion());
        body.put("snapshot_digest", now.snapshotDigest());
        body.put("books", now.books());
        body.put("checks", now.checks());
        ctx.status(now.ready() ? 200 : 503).json(body);
    }
}
