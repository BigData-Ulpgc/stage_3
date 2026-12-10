package es.ulpgc.bigdata.adapters.sourcegutenberg;

import es.ulpgc.bigdata.adapters.sourcegutenberg.FakeGutenberg.Answer;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.BookNotFoundException;
import es.ulpgc.bigdata.core.domain.error.SourceUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the contract does not say: HTTP codes, timeouts, redirects and the pause of the replica. */
class GutenbergSourceTest {

    private static final BookId BOOK = new BookId(1342);
    private static final String TEXT = "Title: Red Boat\r\n*** START OF THE PROJECT GUTENBERG EBOOK X ***\r\nÑandú\r\n";
    private static final Duration TIMEOUT = Duration.ofSeconds(2);

    private final FakeGutenberg gutenberg = FakeGutenberg.start();
    private final MutableClock clock = new MutableClock();
    private final List<Duration> waits = new ArrayList<>();
    private final Throttle throttle = new Throttle(clock, pause -> {
        waits.add(pause);
        clock.advance(pause);
    });

    @AfterEach
    void stopServer() {
        gutenberg.close();
    }

    private GutenbergSource source(Duration requestTimeout) {
        return new GutenbergSource(gutenberg.baseUrl(), TIMEOUT, requestTimeout, throttle);
    }

    private GutenbergSource source() {
        return source(TIMEOUT);
    }

    /** Whichever fires first: the bound of the whole download, or the timeout of the headers. */
    private static boolean mentionsTimeout(SourceUnavailableException e) {
        return e.getMessage().toLowerCase(Locale.ROOT).contains("timeout");
    }

    @Test
    void downloadsTheTextUntouched() {
        gutenberg.serve(BOOK, TEXT);

        assertEquals(TEXT, source().fetch(BOOK));                  // \r\n and UTF-8 kept
    }

    @Test
    void theDefaultUrlIsTheCacheOfGutenberg() {
        GutenbergSource real = new GutenbergSource(GutenbergSource.DEFAULT_BASE_URL, TIMEOUT, TIMEOUT);

        assertEquals("https://www.gutenberg.org/cache/epub/1342/pg1342.txt", real.uriOf(BOOK).toString());
    }

    @Test
    void aTrailingSlashInTheBaseUrlIsIgnored() {
        gutenberg.serve(BOOK, TEXT);

        assertEquals(TEXT, new GutenbergSource(gutenberg.baseUrl() + "/", TIMEOUT, TIMEOUT).fetch(BOOK));
    }

    @Test
    void itSaysWhoIsDownloading() {
        gutenberg.serve(BOOK, TEXT);
        source().fetch(BOOK);

        assertEquals(GutenbergSource.USER_AGENT, gutenberg.userAgentOn(FakeGutenberg.pathOf(BOOK)));
    }

    @Test
    void goneIsPermanentLikeNotFound() {
        gutenberg.answer(FakeGutenberg.pathOf(BOOK), Answer.of(410, "gone"));

        assertEquals(BOOK, assertThrows(BookNotFoundException.class, () -> source().fetch(BOOK)).book());
    }

    @Test
    void serverErrorsAreTransientAndDoNotPause() {
        gutenberg.answer(FakeGutenberg.pathOf(BOOK), Answer.of(503, "busy"));

        SourceUnavailableException e = assertThrows(SourceUnavailableException.class, () -> source().fetch(BOOK));
        assertTrue(e.getMessage().contains("HTTP 503"), e.getMessage());
        assertEquals(Duration.ZERO, throttle.remaining());
    }

    /** 429, then the 403 of the anti-bot protection: each download waits for the pause before asking. */
    @Test
    void aRefusalPausesTheReplicaAndEveryNextDownloadWaitsForIt() {
        BookId tooMany = new BookId(429);
        BookId forbidden = new BookId(403);
        gutenberg.answer(FakeGutenberg.pathOf(tooMany), Answer.of(429, "slow down"));
        gutenberg.answer(FakeGutenberg.pathOf(forbidden), Answer.of(403, "go away"));
        gutenberg.serve(BOOK, TEXT);

        assertThrows(SourceUnavailableException.class, () -> source().fetch(tooMany));
        assertThrows(SourceUnavailableException.class, () -> source().fetch(forbidden));
        assertEquals(TEXT, source().fetch(BOOK));

        assertEquals(List.of(Duration.ofSeconds(15), Duration.ofSeconds(30)), waits);
    }

    @Test
    void aRedirectIsFollowed() {
        gutenberg.answer(FakeGutenberg.pathOf(BOOK), Answer.redirectTo(gutenberg.baseUrl() + "/mirror/pg1342.txt"));
        gutenberg.answer("/cache/epub/mirror/pg1342.txt", Answer.of(200, TEXT));

        assertEquals(TEXT, source().fetch(BOOK));
    }

    @Test
    void aSlowAnswerBeforeTheHeadersIsATransientTimeout() {
        gutenberg.answer(FakeGutenberg.pathOf(BOOK), Answer.of(200, TEXT).delayedBy(3_000));

        SourceUnavailableException e = assertThrows(SourceUnavailableException.class,
                () -> source(Duration.ofMillis(300)).fetch(BOOK));
        assertTrue(mentionsTimeout(e), e.getMessage());
    }

    /** The timeout of HttpRequest alone only covers the headers: the whole download is bounded. */
    @Test
    void aBodyThatArrivesTooSlowlyIsATransientTimeoutToo() {
        gutenberg.answer(FakeGutenberg.pathOf(BOOK), Answer.of(200, TEXT).trickled());
        long start = System.nanoTime();

        SourceUnavailableException e = assertThrows(SourceUnavailableException.class,
                () -> source(Duration.ofMillis(800)).fetch(BOOK));

        long millis = (System.nanoTime() - start) / 1_000_000;
        assertTrue(mentionsTimeout(e), e.getMessage());
        assertTrue(millis < 2_500, "gave up after " + millis + " ms, the body takes 3 s");
    }

    @Test
    void aServerThatDoesNotAnswerIsTransient() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();                     // free, and nobody listens once closed
        }
        GutenbergSource nowhere = new GutenbergSource("http://127.0.0.1:" + closedPort, TIMEOUT, TIMEOUT);

        assertThrows(SourceUnavailableException.class, () -> nowhere.fetch(BOOK));
    }

    @Test
    void anInterruptedWaitKeepsTheInterruptForTheWorker() {
        Throttle interrupted = new Throttle(clock, pause -> {
            throw new InterruptedException("stopping");
        });
        interrupted.throttled();
        GutenbergSource source = new GutenbergSource(gutenberg.baseUrl(), TIMEOUT, TIMEOUT, interrupted);

        SourceUnavailableException e = assertThrows(SourceUnavailableException.class, () -> source.fetch(BOOK));

        assertTrue(Thread.interrupted(), "the interrupt flag is set again (and cleared here)");
        assertInstanceOf(InterruptedException.class, e.getCause());
    }

    @Test
    void aMalformedBaseUrlFailsAtStartUp() {
        assertThrows(IllegalArgumentException.class, () -> new GutenbergSource("http://bad host/", TIMEOUT, TIMEOUT));
    }
}
