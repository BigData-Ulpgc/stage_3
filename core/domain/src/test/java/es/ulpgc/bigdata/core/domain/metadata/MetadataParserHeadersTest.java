package es.ulpgc.bigdata.core.domain.metadata;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Properties of the parser over real data (FB-1, DR-03), in src/test/resources/headers:
 * <ul>
 *   <li>{@code real/}: the headers of the 200 books of shared/book_ids.txt, downloaded once with
 *       scripts/metadata/header_survey.py (the text before the START marker);</li>
 *   <li>{@code synthetic/}: the headers of the first 200 books of the synthetic dataset
 *       (scripts/dataset/generate_dataset.py --count 200, default seed).</li>
 * </ul>
 * No value may contain the name of another field (what FB-1 produced), nor a line break; and
 * {@code expected-metadata.tsv} fixes the result for every real book, so any change of the
 * parser that changes a real result shows up here.
 */
class MetadataParserHeadersTest {

    /** Every "Field:" seen in Gutenberg headers; a value containing one took a line it should not. */
    private static final Pattern FIELD_NAME = Pattern.compile(
            "\\b(Title|Author|Creator|Release date|Language|Original publication|Credits|Translator|"
                    + "Illustrator|Editor|Contributor|Most recently updated):");

    private static final String NULL = "\\N";

    private final MetadataParser parser = new MetadataParser();

    /** id → header text, from one folder of resources (files named &lt;id&gt;.txt). */
    private static Map<BookId, String> headers(String folder) {
        try {
            Path dir = Path.of(Objects.requireNonNull(
                    MetadataParserHeadersTest.class.getResource("/headers/" + folder), folder).toURI());
            Map<BookId, String> headers = new TreeMap<>();
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".txt")).toList()) {
                    String name = file.getFileName().toString();
                    BookId id = BookId.parse(name.substring(0, name.length() - 4)).orElseThrow();
                    headers.put(id, Files.readString(file, StandardCharsets.UTF_8));
                }
            }
            return headers;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> textValues(BookMetadata m) {
        List<String> values = new ArrayList<>();
        for (String v : new String[]{m.title(), m.author(), m.language(), m.releaseDate()}) {
            if (v != null) {
                values.add(v);
            }
        }
        return values;
    }

    private void assertNoValueTookAnotherLine(Map<BookId, String> headers) {
        List<String> problems = new ArrayList<>();
        headers.forEach((id, header) -> {
            for (String value : textValues(parser.parse(id, header))) {
                if (FIELD_NAME.matcher(value).find() || value.contains("\n") || value.contains("\r")
                        || value.isBlank() || !value.equals(value.strip())) {
                    problems.add(id + ": '" + value + "'");
                }
            }
        });
        assertEquals(List.of(), problems);
    }

    @Test
    void theRealHeadersAreAllThere() {
        assertEquals(200, headers("real").size());
        assertEquals(200, headers("synthetic").size());
    }

    @Test
    void noRealValueContainsAnotherField() {
        assertNoValueTookAnotherLine(headers("real"));
    }

    @Test
    void noSyntheticValueContainsAnotherField() {
        assertNoValueTookAnotherLine(headers("synthetic"));
    }

    /** The property is not vacuous: the parser does find the fields. */
    @Test
    void everyHeaderHasATitleAndAYear() {
        for (String folder : List.of("real", "synthetic")) {
            headers(folder).forEach((id, header) -> {
                BookMetadata m = parser.parse(id, header);
                assertTrue(m.title() != null && m.year() != null, folder + " " + id + ": " + m);
            });
        }
    }

    /** One line per real book: the result the parser must keep giving. */
    @Test
    void theRealResultsAreTheExpectedOnes() throws IOException, URISyntaxException {
        Path expected = Path.of(Objects.requireNonNull(getClass().getResource("/headers/expected-metadata.tsv")).toURI());
        List<String> want = Files.readAllLines(expected, StandardCharsets.UTF_8).stream()
                .filter(l -> !l.startsWith("#")).toList();

        List<String> got = headers("real").entrySet().stream()
                .map(e -> row(parser.parse(e.getKey(), e.getValue()))).collect(Collectors.toList());

        assertEquals(want, got);
    }

    /** id, title, author, language, year, year source, release date; \N for null. */
    static String row(BookMetadata m) {
        return Stream.of(m.id(), m.title(), m.author(), m.language(), m.year(),
                        m.yearSource() == null ? null : m.yearSource().key(), m.releaseDate())
                .map(v -> v == null ? NULL : v.toString())
                .collect(Collectors.joining("\t"));
    }
}
