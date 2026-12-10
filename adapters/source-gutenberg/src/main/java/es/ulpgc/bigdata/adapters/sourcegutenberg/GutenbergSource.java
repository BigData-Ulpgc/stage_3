package es.ulpgc.bigdata.adapters.sourcegutenberg;

import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.BookNotFoundException;
import es.ulpgc.bigdata.core.domain.error.SourceUnavailableException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Downloads the raw text of a book from Project Gutenberg, {@code <base>/<id>/pg<id>.txt}
 * (Stage 2's GutenbergClient with the types of the core).
 *
 * <ul>
 *   <li>404 and 410 are {@link BookNotFoundException} (permanent); 5xx, timeouts and network
 *       errors are {@link SourceUnavailableException} (retried by the coordination).</li>
 *   <li>429 and 403 also are, and they pause the whole replica ({@link Throttle}): the core
 *       knows nothing about HTTP, so the source protects itself.</li>
 *   <li>The request timeout bounds the WHOLE download, body included: the timeout of
 *       {@code HttpRequest} alone only covers the headers (measured in Stage 2).</li>
 *   <li>The base URL is a setting, so the tests use a local server and never Gutenberg.</li>
 * </ul>
 *
 * <p>Thread-safe: one instance, one connection pool and one pause per worker.
 */
public final class GutenbergSource implements BookSource {

    public static final String DEFAULT_BASE_URL = "https://www.gutenberg.org/cache/epub";
    static final String USER_AGENT = "stage3-search-engine/0.1 (ULPGC Big Data course; educational use)";

    private final String baseUrl;
    private final Duration requestTimeout;
    private final HttpClient http;
    private final Throttle throttle;

    /**
     * @param connectTimeout to open the connection
     * @param requestTimeout for the whole download
     * @throws IllegalArgumentException the base URL is malformed (checked at start-up)
     */
    public GutenbergSource(String baseUrl, Duration connectTimeout, Duration requestTimeout) {
        this(baseUrl, connectTimeout, requestTimeout,
                new Throttle(Clock.systemUTC(), pause -> Thread.sleep(pause.toMillis())));
    }

    GutenbergSource(String baseUrl, Duration connectTimeout, Duration requestTimeout, Throttle throttle) {
        this.baseUrl = withoutTrailingSlash(Objects.requireNonNull(baseUrl, "baseUrl"));
        URI.create(this.baseUrl);
        this.requestTimeout = Objects.requireNonNull(requestTimeout, "requestTimeout");
        this.throttle = Objects.requireNonNull(throttle, "throttle");
        this.http = HttpClient.newBuilder()
                .connectTimeout(Objects.requireNonNull(connectTimeout, "connectTimeout"))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public String fetch(BookId id) {
        URI uri = uriOf(id);
        try {
            throttle.awaitClearance();
            return bodyOf(id, uri, download(id, uri));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();                 // the worker is stopping
            throw new SourceUnavailableException(id, "interrupted downloading " + uri, e);
        }
    }

    @Override
    public String describe() {
        return "gutenberg " + baseUrl;
    }

    URI uriOf(BookId id) {
        return URI.create(baseUrl + "/" + id + "/pg" + id + ".txt");
    }

    private HttpResponse<String> download(BookId id, URI uri) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        CompletableFuture<HttpResponse<String>> download = http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        try {
            return download.get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            download.cancel(true);
            throw new SourceUnavailableException(id, "timeout (" + requestTimeout.toMillis() + " ms) downloading " + uri, e);
        } catch (InterruptedException e) {
            download.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw unavailable(id, uri, e.getCause());
        }
    }

    private String bodyOf(BookId id, URI uri, HttpResponse<String> response) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            throttle.succeeded();
            return response.body();
        }
        if (status == 404 || status == 410) {
            throw new BookNotFoundException(id);
        }
        if (status == 429 || status == 403) {
            throttle.throttled();
            throw new SourceUnavailableException(id, "HTTP " + status + " from " + uri
                    + ": Gutenberg throttles us, this worker pauses its downloads");
        }
        throw new SourceUnavailableException(id, "HTTP " + status + " from " + uri);
    }

    /** An I/O failure (timeout of the headers included) is transient; anything else is a bug. */
    private static RuntimeException unavailable(BookId id, URI uri, Throwable cause) {
        if (cause instanceof IOException) {
            return new SourceUnavailableException(id, cause.getClass().getSimpleName() + " downloading " + uri, cause);
        }
        return new IllegalStateException("unexpected failure downloading " + uri, cause);
    }

    private static String withoutTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
