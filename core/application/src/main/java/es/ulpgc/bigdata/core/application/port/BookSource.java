package es.ulpgc.bigdata.core.application.port;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.BookNotFoundException;
import es.ulpgc.bigdata.core.domain.error.SourceUnavailableException;

/**
 * Where the raw text of a book comes from. Owner: Carlos (CF-05). Adapters: source-gutenberg
 * (download) and source-local (pg&lt;id&gt;.txt files: benchmarks and the synthetic dataset).
 *
 * <p>It returns the text untouched; splitting header and body is a domain rule (the Gutenberg
 * START marker), done once in the core instead of in every source. The two failures are
 * different exceptions because the coordination treats them differently: NOT_FOUND is permanent,
 * DOWNLOAD_FAILED is retried.
 */
public interface BookSource {

    /**
     * @return the complete raw text of the book
     * @throws BookNotFoundException      the source does not have this book
     * @throws SourceUnavailableException it could not be read now; retrying may work
     */
    String fetch(BookId id);

    /** One line for the start-up log and /ops/status, e.g. "gutenberg https://www.gutenberg.org/cache/epub". */
    default String describe() {
        return getClass().getSimpleName();
    }
}
