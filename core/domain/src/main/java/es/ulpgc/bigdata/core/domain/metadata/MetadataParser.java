package es.ulpgc.bigdata.core.domain.metadata;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts the metadata from a Project Gutenberg header (Stage 2's parser, shared/SPEC.md).
 *
 * <p>Rules of the common contract:
 * <ul>
 *   <li>the FIRST line that starts with "Title:", "Author:"... is used;</li>
 *   <li>the value is the rest of THAT line only, trimmed; a missing or empty field is null;</li>
 *   <li>in "Release date", whatever starts at the first "[" is dropped: "[eBook #1342]".</li>
 * </ul>
 * Stage 2 rules (contract §6.3): language is the ISO 639-1 code of the first language; year is
 * the last 4-digit number of "Original publication" (year of the work) or, if there is none, of
 * "Release date" (year of the e-book); author is "Author:", or "Creator:" if there is no
 * "Author:" line with a value. "Translator:" never counts.
 *
 * <p><b>FB-1.</b> In Stage 2 the patterns were {@code ^Author:\s*(.+)$}: {@code \s*} also
 * matches the line break, so an empty {@code Author:} took the next line as its value (for
 * example "Release date: ..."). Now the separator is horizontal only ({@code [ \t]*}) and the
 * value never crosses a line: an empty field is null. The same correction applies to the six
 * fields. Also, a "Release date:" with only "[eBook #n]" gave "[eBook #n]" as the date; now it
 * is null.
 *
 * <p>Pure function: it receives text and returns metadata; it reads no file.
 */
public final class MetadataParser {

    // MULTILINE: ^ and $ are the start and end of EACH LINE. [ \t]* never crosses a line, and
    // the value [^\n]* stops at the end of its own line.
    private static final Pattern TITLE = field("Title");
    private static final Pattern AUTHOR = field("Author");
    private static final Pattern CREATOR = field("Creator");
    private static final Pattern ORIGINAL_PUBLICATION = field("Original publication");
    private static final Pattern LANGUAGE = field("Language");
    /** The value stops at the first "[", which starts the "[eBook #n]" note. */
    private static final Pattern RELEASE_DATE =
            Pattern.compile("^Release date:[ \\t]*([^\\[\\n]*)", Pattern.MULTILINE);

    /** A 4-digit number on its own ("1998", not the "1998" inside "19987"). */
    private static final Pattern YEAR = Pattern.compile("\\b(\\d{4})\\b");

    private static Pattern field(String name) {
        return Pattern.compile("^" + Pattern.quote(name + ":") + "[ \\t]*([^\\n]*)$", Pattern.MULTILINE);
    }

    /**
     * @param id     the book the header belongs to
     * @param header the header text (everything before the START marker)
     */
    public BookMetadata parse(BookId id, String header) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(header, "header");

        String text = normalizeLineEndings(header);

        String author = firstValue(AUTHOR, text);
        if (author == null) {
            author = firstValue(CREATOR, text);
        }

        String releaseDate = firstValue(RELEASE_DATE, text);
        Integer originalYear = yearOf(firstValue(ORIGINAL_PUBLICATION, text));
        Integer releaseYear = yearOf(releaseDate);

        Integer year = null;
        YearSource yearSource = null;
        if (originalYear != null) {
            year = originalYear;
            yearSource = YearSource.ORIGINAL_PUBLICATION;
        } else if (releaseYear != null) {
            year = releaseYear;
            yearSource = YearSource.RELEASE_DATE;
        }

        return new BookMetadata(id, firstValue(TITLE, text), author,
                LanguageCodes.toIso(firstValue(LANGUAGE, text)), year, yearSource, releaseDate);
    }

    /** CRLF (Windows) and lone CR (old Mac) to LF, so that no \r ends up inside a value. */
    static String normalizeLineEndings(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * Value of the FIRST line of the field, trimmed; null if there is no such line or its value
     * is empty. An empty first line does not fall through to a later one: the contract reads
     * the first line, and a later "Author:" would belong to another section.
     */
    static String firstValue(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return null;
        }
        String value = m.group(1).strip();
        return value.isEmpty() ? null : value;
    }

    /**
     * LAST 4-digit number of a date ("June 1, 1998" -> 1998; "London: Griffiths, Becket, and
     * DeHondt, 1761" -> 1761), or null. The last one, because the year closes both formats.
     */
    static Integer yearOf(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = YEAR.matcher(text);
        Integer last = null;
        while (m.find()) {
            last = Integer.parseInt(m.group(1));
        }
        return last;
    }
}
