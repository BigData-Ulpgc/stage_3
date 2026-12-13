package es.ulpgc.bigdata.adapters.http;

import es.ulpgc.bigdata.core.application.search.BookNotPublishedException;
import es.ulpgc.bigdata.core.application.search.IndexNotReadyException;
import es.ulpgc.bigdata.core.application.search.InvalidQueryException;
import es.ulpgc.bigdata.core.application.search.SearchBooks;
import es.ulpgc.bigdata.core.application.search.SearchQuery;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import io.javalin.Javalin;
import io.javalin.http.Context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The public search routes of api/search-openapi.yaml on the worker: {@code GET /search},
 * {@code GET /books/{book_id}} and {@code GET /search/filters} (nginx publishes them under
 * {@code /api}). It only translates (DP-03): the request into a call of {@link SearchBooks}, the
 * result into JSON, the exceptions of the use case into the codes of the contract:
 *
 * <pre>
 *   InvalidQueryException      400 MISSING_PARAMETER | INVALID_PARAMETER, with its field
 *   BookNotPublishedException  404 NOT_FOUND, field book_id
 *   IndexNotReadyException     503 INDEX_NOT_READY
 * </pre>
 *
 * The body and the headers of an answer come from the SAME snapshot, the one the use case
 * returns with the result.
 */
public final class SearchRoutes {

    private final SearchBooks search;

    public SearchRoutes(SearchBooks search) {
        this.search = Objects.requireNonNull(search, "search");
    }

    /** Adds the routes and the handlers of their errors to a server of {@link WorkerHttpServer}. */
    public void register(Javalin app) {
        app.get("/search", this::search);
        app.get("/books/{book_id}", this::book);
        app.get("/search/filters", this::filters);
        app.exception(InvalidQueryException.class, (e, ctx) -> WorkerHttpServer.writeError(ctx, 400,
                e.reason() == InvalidQueryException.Reason.MISSING ? "MISSING_PARAMETER" : "INVALID_PARAMETER",
                e.getMessage(), e.field()));
        app.exception(BookNotPublishedException.class, (e, ctx) -> WorkerHttpServer.writeError(ctx, 404,
                "NOT_FOUND", e.getMessage(), "book_id"));
        app.exception(IndexNotReadyException.class, (e, ctx) -> WorkerHttpServer.writeError(ctx, 503,
                "INDEX_NOT_READY", e.getMessage(), null));
    }

    private void search(Context ctx) {
        SearchBooks.SearchResult result = search.search(queryParams(ctx));
        SearchQuery query = result.query();

        Map<String, Object> filters = new LinkedHashMap<>();
        if (query.author() != null) {
            filters.put("author", query.author());
        }
        if (query.language() != null) {
            filters.put("language", query.language());
        }
        if (query.year() != null) {
            filters.put("year", query.year());
        }
        List<Map<String, Object>> results = new ArrayList<>(result.page().size());
        result.page().forEach(book -> results.add(summary(book)));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("query", query.q());
        body.put("filters", filters);
        body.put("total", result.total());
        body.put("offset", query.offset());
        body.put("limit", query.limit());
        body.put("index_version", result.snapshot().version());
        body.put("snapshot_digest", result.snapshot().booksDigest());
        body.put("results", results);
        WorkerHttpServer.snapshotHeaders(ctx, result.snapshot());
        ctx.json(body);
    }

    private void book(Context ctx) {
        SearchBooks.BookResult result = search.book(ctx.pathParam("book_id"));
        BookMetadata book = result.book();
        Map<String, Object> body = summary(book);
        body.put("year_source", book.yearSource() == null ? null : book.yearSource().key());
        body.put("release_date", book.releaseDate());
        body.put("index_version", result.snapshot().version());
        body.put("snapshot_digest", result.snapshot().booksDigest());
        WorkerHttpServer.snapshotHeaders(ctx, result.snapshot());
        ctx.json(body);
    }

    private void filters(Context ctx) {
        SearchBooks.FilterValues values = search.filters();
        List<Map<String, Object>> languages = new ArrayList<>(values.languages().size());
        values.languages().forEach(language -> {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("code", language.code());
            entry.put("books", language.books());
            languages.add(entry);
        });
        Map<String, Object> years = new LinkedHashMap<>();
        years.put("min", values.minYear());
        years.put("max", values.maxYear());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("books", values.books());
        body.put("languages", languages);
        body.put("years", years);
        body.put("index_version", values.snapshot().version());
        body.put("snapshot_digest", values.snapshot().booksDigest());
        WorkerHttpServer.snapshotHeaders(ctx, values.snapshot());
        ctx.json(body);
    }

    /** The decoded parameters; 400 if the query string is not valid percent-encoding (q=%ZZ). */
    private static Map<String, List<String>> queryParams(Context ctx) {
        try {
            return ctx.queryParamMap();
        } catch (IllegalArgumentException e) {
            throw InvalidQueryException.invalid("q", "the query string is not valid percent-encoding");
        }
    }

    /** BookSummary of the contract. */
    private static Map<String, Object> summary(BookMetadata book) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("book_id", book.id().value());
        summary.put("title", book.title());
        summary.put("author", book.author());
        summary.put("language", book.language());
        summary.put("year", book.year());
        return summary;
    }
}
