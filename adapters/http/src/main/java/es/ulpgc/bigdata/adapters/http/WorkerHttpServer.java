package es.ulpgc.bigdata.adapters.http;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpResponseException;
import io.javalin.json.JavalinGson;
import io.javalin.router.EndpointNotFound;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The one HTTP server of a worker (port {@code WORKER_HTTP_PORT}, 7070): the public search routes
 * ({@link SearchRoutes}), and the health and ops routes that other adapters add. It keeps the
 * conventions of Stage 2's ServiceServer and adds the headers of api/search-openapi.yaml:
 *
 * <ul>
 *   <li>JSON with Gson, null fields written as null, so an answer always has the same fields;</li>
 *   <li>an EXPLICIT Jetty thread pool ({@code maxThreads}), a documented setting and not a
 *       hidden default of the framework;</li>
 *   <li>on EVERY answer, errors included: {@code X-Request-Id} (the client's if valid, or a new
 *       one), {@code X-Served-By} (the node id), and {@code X-Index-Version} /
 *       {@code X-Snapshot-Digest} of the version used, or of the version being served when the
 *       request failed; absent if no version is loaded;</li>
 *   <li>the common error body {@code {"error": {code, message, field}}}: 404 NOT_FOUND for a route
 *       that does not exist, 503 INDEX_UNAVAILABLE and STORAGE_UNAVAILABLE for the errors of the
 *       stores, Javalin's own errors with their status, and 500 INTERNAL_ERROR for anything else
 *       (details only in the log);</li>
 *   <li>one log line per request, errors included, except the health checks that Consul and the
 *       gateway send every few seconds:
 *       {@code request id=<X-Request-Id> node=<node> method=GET path=/search status=200 version=7 ms=3}.
 *       With the {@code transition} lines of ingestion and the {@code index} lines of indexing, it is
 *       the evidence of the node-by-task matrix (CF-06, evidence/build-matrix.py). It can be
 *       turned off for the benchmarks, where writing it on every search would weigh on the
 *       latency.</li>
 * </ul>
 *
 * Why EndpointNotFound and not {@code app.error(404)}: Javalin runs the latter for every 404,
 * also the ones a route answers on purpose, and replaces their body (Stage 2, verified there).
 */
public final class WorkerHttpServer {

    public static final String REQUEST_ID = "X-Request-Id";
    public static final String SERVED_BY = "X-Served-By";
    public static final String INDEX_VERSION = "X-Index-Version";
    public static final String SNAPSHOT_DIGEST = "X-Snapshot-Digest";

    /** Smallest pool Jetty accepts with its acceptor and selector threads, plus a worker. */
    public static final int MIN_THREADS = 8;
    private static final int IDLE_TIMEOUT_MS = 60_000;
    private static final Pattern VALID_REQUEST_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final String HEALTH = "/health";
    private static final String STARTED = "worker.started";
    private static final Logger LOG = LoggerFactory.getLogger(WorkerHttpServer.class);
    static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();

    private WorkerHttpServer() {
    }

    /** A server that logs each request. */
    public static Javalin create(NodeId node, int maxThreads, Supplier<Optional<IndexSnapshot>> served) {
        return create(node, maxThreads, served, true);
    }

    /**
     * @param node        the node id, sent in {@code X-Served-By}
     * @param maxThreads  maximum request threads of the worker (>= {@link #MIN_THREADS})
     * @param served      the version being served, for the headers of an answer that did not set
     *                    them (an error); empty while none is loaded. Called once per such answer.
     * @param logRequests whether each request leaves its {@code request} log line
     */
    public static Javalin create(NodeId node, int maxThreads, Supplier<Optional<IndexSnapshot>> served,
                                 boolean logRequests) {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(served, "served");
        if (maxThreads < MIN_THREADS) {
            throw new IllegalArgumentException("maxThreads must be >= " + MIN_THREADS + ", got " + maxThreads);
        }
        Javalin app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            config.http.defaultContentType = "application/json";
            config.jsonMapper(new JavalinGson(GSON, false));
            QueuedThreadPool pool = new QueuedThreadPool(maxThreads, MIN_THREADS, IDLE_TIMEOUT_MS);
            pool.setName("worker-http");
            config.jetty.threadPool = pool;
        });

        app.before(ctx -> {
            ctx.attribute(STARTED, System.nanoTime());
            String requestId = ctx.header(REQUEST_ID);
            if (requestId == null || !VALID_REQUEST_ID.matcher(requestId).matches()) {
                requestId = UUID.randomUUID().toString();
            }
            ctx.header(REQUEST_ID, requestId);
            ctx.header(SERVED_BY, node.value());
        });
        // After the route AND its exception handler: an error also says which version was served.
        app.after(ctx -> {
            if (ctx.res().getHeader(INDEX_VERSION) == null) {
                served.get().ifPresent(snapshot -> snapshotHeaders(ctx, snapshot));
            }
            if (logRequests && !ctx.path().startsWith(HEALTH)) {
                logRequest(ctx, node);
            }
        });

        app.exception(EndpointNotFound.class, (e, ctx) -> writeError(ctx, 404, "NOT_FOUND",
                "no route " + ctx.method() + " " + ctx.path(), null));
        app.exception(IndexUnavailableException.class, (e, ctx) -> {
            LOG.warn("Index unavailable on {} {}: {}", ctx.method(), ctx.path(), e.getMessage());
            writeError(ctx, 503, "INDEX_UNAVAILABLE", e.getMessage(), null);
        });
        app.exception(StorageUnavailableException.class, (e, ctx) -> {
            LOG.warn("Storage unavailable on {} {}: {}", ctx.method(), ctx.path(), e.getMessage());
            writeError(ctx, 503, "STORAGE_UNAVAILABLE", e.getMessage(), null);
        });
        app.exception(HttpResponseException.class, (e, ctx) -> writeError(ctx, e.getStatus(),
                e.getStatus() == 404 ? "NOT_FOUND" : e.getStatus() < 500 ? "INVALID_PARAMETER" : "INTERNAL_ERROR",
                e.getMessage(), null));
        app.exception(Exception.class, (e, ctx) -> {
            LOG.error("Unexpected error on {} {} (request {})", ctx.method(), ctx.path(), ctx.res().getHeader(REQUEST_ID), e);
            writeError(ctx, 500, "INTERNAL_ERROR", "internal error", null);
        });
        return app;
    }

    /** The trace of one answered request: which node answered it, and from which version. */
    private static void logRequest(Context ctx, NodeId node) {
        Long started = ctx.attribute(STARTED);
        long millis = started == null ? -1 : (System.nanoTime() - started) / 1_000_000;
        String version = ctx.res().getHeader(INDEX_VERSION);
        LOG.info("request id={} node={} method={} path={} status={} version={} ms={}",
                ctx.res().getHeader(REQUEST_ID), node.value(), ctx.method(), ctx.path(), ctx.statusCode(),
                version == null ? "-" : version, millis);
    }

    /** The headers of the version an answer was computed from. */
    static void snapshotHeaders(Context ctx, IndexSnapshot snapshot) {
        ctx.header(INDEX_VERSION, Long.toString(snapshot.version()));
        ctx.header(SNAPSHOT_DIGEST, snapshot.booksDigest());
    }

    /**
     * The common error body with this status, for the handlers that other adapters add, so every
     * error of the worker has the same shape.
     *
     * @param field the request parameter that caused it, or null (written as null)
     */
    public static void writeError(Context ctx, int status, String code, String message, String field) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code);
        error.put("message", message);
        error.put("field", field);
        ctx.status(status).json(Map.of("error", error));
    }
}
