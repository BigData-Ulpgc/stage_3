package es.ulpgc.bigdata.adapters.sourcegutenberg;

import es.ulpgc.bigdata.core.application.contract.BookSourceContract;
import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.domain.book.BookId;
import org.junit.jupiter.api.AfterEach;

import java.time.Duration;
import java.util.Map;

/** The same contract as the fake, against a local server with Gutenberg's paths. */
class GutenbergSourceContractTest extends BookSourceContract {

    private final FakeGutenberg gutenberg = FakeGutenberg.start();

    @AfterEach
    void stopServer() {
        gutenberg.close();
    }

    @Override
    protected BookSource sourceWith(Map<BookId, String> texts) {
        texts.forEach(gutenberg::serve);
        return new GutenbergSource(gutenberg.baseUrl(), Duration.ofSeconds(2), Duration.ofSeconds(2));
    }
}
