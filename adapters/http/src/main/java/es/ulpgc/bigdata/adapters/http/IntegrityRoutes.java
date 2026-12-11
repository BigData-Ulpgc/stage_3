package es.ulpgc.bigdata.adapters.http;

import es.ulpgc.bigdata.core.application.integrity.CheckIntegrity;
import es.ulpgc.bigdata.core.application.integrity.IntegrityReport;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookRanges;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * {@code GET /ops/integrity} of api/worker-openapi.yaml (CF-08): the integrity check of the cluster,
 * called before and after each failure test.
 *
 * <pre>
 *   books   the seeded books, as in SEED_BOOKS (1-500,1342), to find the lost ones; optional
 *   sample  how many stored books to read back and compare with their sha256 (default 50)
 * </pre>
 *
 * 200 with the report, whatever its verdict; 503 with the same body when a store did not answer,
 * so that a script tells "unreachable" from "lost" by the status alone.
 */
public final class IntegrityRoutes {

    static final int DEFAULT_SAMPLE = 50;
    static final int MAX_SAMPLE = 10_000;

    private final Supplier<CheckIntegrity> integrity;

    /** @param integrity called on every request; it may open the stores on its first call */
    public IntegrityRoutes(Supplier<CheckIntegrity> integrity) {
        this.integrity = Objects.requireNonNull(integrity, "integrity");
    }

    public void register(Javalin app) {
        app.get("/ops/integrity", this::check);
    }

    private void check(Context ctx) {
        Optional<List<BookId>> books;
        int sample;
        try {
            books = Optional.ofNullable(ctx.queryParam("books")).map(BookRanges::parse);
        } catch (IllegalArgumentException e) {
            WorkerHttpServer.writeError(ctx, 400, "INVALID_PARAMETER", e.getMessage(), "books");
            return;
        }
        try {
            sample = sample(ctx.queryParam("sample"));
        } catch (IllegalArgumentException e) {
            WorkerHttpServer.writeError(ctx, 400, "INVALID_PARAMETER", e.getMessage(), "sample");
            return;
        }
        IntegrityReport report = integrity.get().check(books, sample);
        ctx.status(report.verdict() == IntegrityReport.Verdict.UNREACHABLE ? 503 : 200).json(body(report));
    }

    private static int sample(String text) {
        if (text == null) {
            return DEFAULT_SAMPLE;
        }
        int sample;
        try {
            sample = Integer.parseInt(text.strip());
        } catch (NumberFormatException e) {
            sample = -1;
        }
        if (sample < 0 || sample > MAX_SAMPLE) {
            throw new IllegalArgumentException("sample must be a number from 0 to " + MAX_SAMPLE + ": " + text);
        }
        return sample;
    }

    private static Map<String, Object> body(IntegrityReport report) {
        Map<String, Object> books = new LinkedHashMap<>();
        report.books().forEach((state, count) -> books.put(state.name(), count));
        List<Map<String, Object>> problems = new ArrayList<>();
        for (IntegrityReport.Problem problem : report.problems()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("kind", problem.kind().name());
            entry.put("broken", problem.kind().broken());
            entry.put("meaning", problem.kind().meaning());
            entry.put("count", problem.count());
            entry.put("examples", problem.examples().stream().map(BookId::value).toList());
            problems.add(entry);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("checked_at", report.checkedAt().toString());
        body.put("verdict", report.verdict().name());
        body.put("unreachable", report.unreachable().orElse(null));
        body.put("books", books);
        body.put("current_version", report.currentVersion());
        body.put("current_books", report.currentBooks());
        body.put("content_checked", report.contentChecked());
        body.put("problems", problems);
        return body;
    }
}
