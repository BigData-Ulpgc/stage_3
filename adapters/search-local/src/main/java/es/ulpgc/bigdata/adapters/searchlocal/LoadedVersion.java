package es.ulpgc.bigdata.adapters.searchlocal;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.bson.Document;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** One complete version in memory, immutable. Read from its artifact (docs/index-formats.md). */
record LoadedVersion(IndexSnapshot snapshot, Map<String, List<BookId>> postings,
                     Map<BookId, BookMetadata> books) {

    static final int FORMAT = 1;

    /** Version 0 has no artifact: nothing was published. */
    static LoadedVersion empty(Manifest manifest) {
        return new LoadedVersion(IndexSnapshot.of(manifest), Map.of(), Map.of());
    }

    /**
     * Parses an artifact whose sha256 already matched, and still checks that it is the version the
     * manifest describes: same number, exactly the same books, postings only of those books.
     */
    static LoadedVersion parse(InputStream gzip, Manifest manifest) throws IOException {
        try (BufferedReader in = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(gzip, 1 << 16), StandardCharsets.UTF_8), 1 << 16)) {
            Document header = Document.parse(line(in));
            check(Integer.valueOf(FORMAT).equals(header.getInteger("format")),
                    "unknown artifact format " + header.get("format"));
            check(number(header, "version") == manifest.version(), "the artifact is of version " + header.get("version"));

            int bookCount = (int) number(header, "books");
            Map<Integer, BookId> ids = new HashMap<>();
            Map<BookId, BookMetadata> books = new HashMap<>();
            for (int i = 0; i < bookCount; i++) {
                BookMetadata book = metadata(Document.parse(line(in)));
                ids.put(book.id().value(), book.id());
                books.put(book.id(), book);
            }
            check(books.keySet().equals(manifest.books()), "its books are not those of the manifest");

            int termCount = (int) number(header, "terms");
            Map<String, List<BookId>> postings = new HashMap<>(termCount * 4 / 3 + 1);
            for (int i = 0; i < termCount; i++) {
                String line = line(in);
                int tab = line.indexOf('\t');
                check(tab > 0, "term line without a tab");
                check(postings.put(line.substring(0, tab), list(line.substring(tab + 1), ids)) == null,
                        "a term is repeated");
            }
            check(in.readLine() == null, "there is data after the last term");
            return new LoadedVersion(IndexSnapshot.of(manifest), postings, Collections.unmodifiableMap(books));
        } catch (RuntimeException e) {
            if (e instanceof IndexUnavailableException) {
                throw e;
            }
            throw new IndexUnavailableException("malformed artifact of version " + manifest.version(), e);
        }
    }

    /** A posting list: the ids share the BookId objects of the books, so a posting costs a reference. */
    private static List<BookId> list(String text, Map<Integer, BookId> ids) {
        String[] parts = text.split(" ");
        BookId[] list = new BookId[parts.length];
        int previous = 0;
        for (int i = 0; i < parts.length; i++) {
            int id = Integer.parseInt(parts[i]);
            check(id > previous, "a posting list is not sorted");
            list[i] = ids.get(id);
            check(list[i] != null, "a posting of book " + id + ", which is not in the version");
            previous = id;
        }
        return List.of(list);
    }

    private static BookMetadata metadata(Document book) {
        String yearSource = book.getString("year_source");
        return new BookMetadata(new BookId(book.getInteger("id")), book.getString("title"), book.getString("author"),
                book.getString("language"), book.getInteger("year"),
                yearSource == null ? null : YearSource.fromKey(yearSource), book.getString("release_date"));
    }

    private static long number(Document header, String field) {
        return header.get(field, Number.class).longValue();
    }

    private static String line(BufferedReader in) throws IOException {
        String line = in.readLine();
        check(line != null, "the artifact is truncated");
        return line;
    }

    private static void check(boolean ok, String problem) {
        if (!ok) {
            throw new IndexUnavailableException(problem);
        }
    }
}
