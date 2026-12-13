package es.ulpgc.bigdata.core.domain.book;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Splits the raw text of a Project Gutenberg book into header and body, dropping the footer
 * (Stage 1 SPEC §2, Stage 2's BookSplitter unchanged):
 *
 * <pre>
 *   header = everything before the "*** START OF THE|THIS PROJECT GUTENBERG EBOOK" line, trimmed
 *   body   = everything after that line and before the "*** END OF ..." marker, trimmed
 * </pre>
 *
 * <p>A domain rule, done once here instead of in every {@code BookSource} (ADR 0001, decision 3).
 * Line endings are normalized to \n. Pure: no I/O, thread-safe.
 *
 * <p>Empty means the text has no usable START/END markers: a permanent error for that book
 * (INVALID_BOOK).
 */
public final class BookSplitter {

    private static final Pattern START_MARKER =
            Pattern.compile("\\*\\*\\* START OF (THE|THIS) PROJECT GUTENBERG EBOOK.*");
    private static final Pattern END_MARKER =
            Pattern.compile("\\*\\*\\* END OF (THE|THIS) PROJECT GUTENBERG EBOOK.*");

    private BookSplitter() {
    }

    public static Optional<RawBook> split(BookId id, String rawText) {
        String text = rawText.replace("\r\n", "\n");

        Matcher start = START_MARKER.matcher(text);
        if (!start.find()) {
            return Optional.empty();
        }
        Matcher end = END_MARKER.matcher(text);
        if (!end.find(start.end())) {
            return Optional.empty();
        }
        int startLineEnd = text.indexOf('\n', start.end());
        if (startLineEnd == -1 || startLineEnd > end.start()) {
            return Optional.empty();                   // the END marker is on the START line
        }

        String header = text.substring(0, start.start()).trim();
        String body = text.substring(startLineEnd, end.start()).trim();
        return Optional.of(new RawBook(id, header, body));
    }
}
