package es.ulpgc.bigdata.adapters.indexlocal;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import org.bson.Document;
import org.bson.json.JsonWriterSettings;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;

/**
 * The design A artifact, format 1 of docs/index-formats.md: a gzip of UTF-8 lines, a header, one
 * JSON line per book and one line per term. The reader is search-local's {@code LoadedVersion}; the
 * two modules cannot see each other, so the format document is their contract and apps/worker
 * checks that one reads what the other writes.
 */
final class ArtifactFormat {

    static final int FORMAT = 1;

    private static final JsonWriterSettings ONE_LINE = JsonWriterSettings.builder().indent(false).build();

    private ArtifactFormat() {
    }

    /**
     * The artifact of {@code version} with exactly {@code books}: the gzip as it is stored, whose
     * sha256 and size go in the manifest.
     */
    static byte[] encode(long version, Collection<IndexedBook> books) {
        List<IndexedBook> sorted = books.stream().sorted(Comparator.comparing(IndexedBook::id)).toList();
        // Books are visited in ascending id, so every posting list is built already sorted.
        Map<String, List<BookId>> postings = new TreeMap<>();
        for (IndexedBook book : sorted) {
            for (String term : book.terms()) {
                checkTerm(term, book.id());
                postings.computeIfAbsent(term, t -> new ArrayList<>()).add(book.id());
            }
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (Writer out = new OutputStreamWriter(new GZIPOutputStream(bytes, 1 << 16), StandardCharsets.UTF_8)) {
            out.write("{\"format\": " + FORMAT + ", \"version\": " + version + ", \"books\": " + sorted.size()
                    + ", \"terms\": " + postings.size() + "}\n");
            for (IndexedBook book : sorted) {
                out.write(bookLine(book.metadata()));
                out.write('\n');
            }
            StringBuilder line = new StringBuilder();
            for (Map.Entry<String, List<BookId>> entry : postings.entrySet()) {
                line.setLength(0);
                line.append(entry.getKey()).append('\t');
                List<BookId> ids = entry.getValue();
                for (int i = 0; i < ids.size(); i++) {
                    if (i > 0) {
                        line.append(' ');
                    }
                    line.append(ids.get(i).value());
                }
                out.write(line.append('\n').toString());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("writing to memory cannot fail", e);
        }
        return bytes.toByteArray();
    }

    /** The JSON line of a book: every field, null when unknown, in the order of the format document. */
    static String bookLine(BookMetadata m) {
        return new Document("id", m.id().value())
                .append("title", m.title())
                .append("author", m.author())
                .append("language", m.language())
                .append("year", m.year())
                .append("year_source", m.yearSource() == null ? null : m.yearSource().key())
                .append("release_date", m.releaseDate())
                .toJson(ONE_LINE);
    }

    /** A term is written raw before a tab: a tab or a line break inside it would break the file. */
    private static void checkTerm(String term, BookId book) {
        for (int i = 0; i < term.length(); i++) {
            char c = term.charAt(i);
            if (c == '\t' || c == '\n' || c == '\r') {
                throw new IllegalArgumentException("book " + book + " has a term with a tab or a line break: "
                        + term.replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r"));
            }
        }
    }
}
