package es.ulpgc.bigdata.adapters.http;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import es.ulpgc.bigdata.core.application.port.WorkCoordinator;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookRanges;
import es.ulpgc.bigdata.core.domain.task.BookState;
import io.javalin.Javalin;
import io.javalin.http.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * {@code POST /ops/jobs} (CF-03 in the contract): seeds books into the pipeline of a running cluster.
 * Without it, books can only be added with SEED_BOOKS, which needs a restart of the coordinator: the
 * benchmarks of indexing and freshness (DR-10) add a new batch at each repetition.
 *
 * <p>Any worker answers it, on its own connection to Hazelcast. Books already known are left alone
 * ({@link WorkCoordinator#seed}), so seeding twice duplicates nothing.
 *
 * <p>{@code GET /ops/jobs?books=2000001-2000300} counts those books by state: it is how a benchmark
 * follows its batch. It reads the state of each book named and nothing else, so polling it costs the
 * cluster little next to the work measured; {@code GET /ops/integrity} reads every book of the cluster
 * and every stored document.
 */
public final class JobsRoutes {

    static final int MAX_BOOKS = 100_000;
    private static final int MAX_ID = 999_999_999;
    private static final Logger LOG = LoggerFactory.getLogger(JobsRoutes.class);

    private final Supplier<WorkCoordinator> coordinator;

    /** @param coordinator called on every request; it may connect to Hazelcast on its first call */
    public JobsRoutes(Supplier<WorkCoordinator> coordinator) {
        this.coordinator = Objects.requireNonNull(coordinator, "coordinator");
    }

    public void register(Javalin app) {
        app.post("/ops/jobs", this::seed);
        app.get("/ops/jobs", this::progress);
    }

    private void progress(Context ctx) {
        List<BookId> books;
        try {
            String text = ctx.queryParam("books");
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("books is required, e.g. 2000001-2000300");
            }
            books = BookRanges.parse(text);
            if (books.size() > MAX_BOOKS) {
                throw new IllegalArgumentException("at most " + MAX_BOOKS + " books, got " + books.size());
            }
        } catch (IllegalArgumentException e) {
            WorkerHttpServer.writeError(ctx, 400, "INVALID_PARAMETER", e.getMessage(), "books");
            return;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (BookState state : BookState.values()) {
            counts.put(state.name(), 0);
        }
        counts.put("UNKNOWN", 0);
        try {
            WorkCoordinator states = coordinator.get();
            for (BookId book : books) {
                counts.merge(states.state(book).map(Enum::name).orElse("UNKNOWN"), 1, Integer::sum);
            }
        } catch (RuntimeException e) {
            LOG.warn("GET /ops/jobs: reading the states failed", e);
            WorkerHttpServer.writeError(ctx, 503, "COORDINATION_UNAVAILABLE",
                    "the states could not be read: " + e, null);
            return;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("checked_at", Instant.now().toString());
        body.put("requested", books.size());
        body.put("books", counts);
        ctx.json(body);
    }

    private void seed(Context ctx) {
        List<BookId> books;
        try {
            books = books(ctx.body());
        } catch (IllegalArgumentException e) {
            WorkerHttpServer.writeError(ctx, 400, "INVALID_PARAMETER", e.getMessage(), "book_ids");
            return;
        }
        int seeded;
        try {
            seeded = coordinator.get().seed(books);
        } catch (RuntimeException e) {
            // The port has no exception of its own for an outage: the Hazelcast client throws its
            // own. Logged with its stack, so a bug is not mistaken for an outage.
            LOG.warn("POST /ops/jobs: seeding {} books failed", books.size(), e);
            WorkerHttpServer.writeError(ctx, 503, "COORDINATION_UNAVAILABLE",
                    "the books could not be seeded: " + e, null);
            return;
        }
        LOG.info("jobs: requested={} new={}", books.size(), seeded);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requested", books.size());
        body.put("new", seeded);
        ctx.status(202).json(body);
    }

    /** {"book_ids": [1342, 84]}: 1 to MAX_BOOKS whole numbers from 1 to 999999999. */
    static List<BookId> books(String text) {
        JsonElement root;
        try {
            root = JsonParser.parseString(text == null ? "" : text);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("the body is not JSON");
        }
        if (!root.isJsonObject()) {
            throw new IllegalArgumentException("the body must be an object with book_ids");
        }
        JsonObject object = root.getAsJsonObject();
        if (!object.has("book_ids") || !object.get("book_ids").isJsonArray()) {
            throw new IllegalArgumentException("book_ids must be an array of book ids");
        }
        JsonArray ids = object.getAsJsonArray("book_ids");
        if (ids.isEmpty() || ids.size() > MAX_BOOKS) {
            throw new IllegalArgumentException("book_ids must have from 1 to " + MAX_BOOKS + " ids, got " + ids.size());
        }
        List<BookId> books = new ArrayList<>(ids.size());
        for (JsonElement id : ids) {
            books.add(new BookId(id(id)));
        }
        return books;
    }

    private static int id(JsonElement element) {
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            BigDecimal value = element.getAsBigDecimal();
            if (value.signum() > 0 && value.scale() <= 0 && value.compareTo(BigDecimal.valueOf(MAX_ID)) <= 0) {
                return value.intValueExact();
            }
        }
        throw new IllegalArgumentException("a book id must be a whole number from 1 to " + MAX_ID + ": " + element);
    }
}
