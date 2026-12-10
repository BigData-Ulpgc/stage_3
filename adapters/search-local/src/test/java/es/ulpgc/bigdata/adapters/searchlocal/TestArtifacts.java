package es.ulpgc.bigdata.adapters.searchlocal;

import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.bson.Document;
import org.bson.json.JsonWriterSettings;

import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

/** Writes artifacts in the format of docs/index-formats.md, as DR-08 does. */
final class TestArtifacts {

    private TestArtifacts() {
    }

    static byte[] encode(Manifest manifest, Collection<IndexedBook> written) throws Exception {
        List<IndexedBook> books = written.stream().filter(b -> manifest.contains(b.id()))
                .sorted(Comparator.comparing(IndexedBook::id)).toList();
        Map<String, SortedSet<BookId>> postings = new TreeMap<>();
        books.forEach(b -> b.terms().forEach(t -> postings.computeIfAbsent(t, k -> new TreeSet<>()).add(b.id())));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (Writer out = new OutputStreamWriter(new GZIPOutputStream(bytes), StandardCharsets.UTF_8)) {
            out.write("{\"format\": 1, \"version\": " + manifest.version() + ", \"books\": " + books.size()
                    + ", \"terms\": " + postings.size() + "}\n");
            for (IndexedBook book : books) {
                BookMetadata m = book.metadata();
                out.write(new Document("id", m.id().value()).append("title", m.title()).append("author", m.author())
                        .append("language", m.language()).append("year", m.year())
                        .append("year_source", m.yearSource() == null ? null : m.yearSource().key())
                        .append("release_date", m.releaseDate())
                        .toJson(JsonWriterSettings.builder().indent(false).build()) + "\n");
            }
            for (Map.Entry<String, SortedSet<BookId>> entry : postings.entrySet()) {
                out.write(entry.getKey() + "\t" + entry.getValue().stream().map(BookId::toString)
                        .collect(Collectors.joining(" ")) + "\n");
            }
        }
        return bytes.toByteArray();
    }

    static Manifest with(Manifest m, String location, byte[] bytes) throws Exception {
        String sha256 = Digests.sha256(bytes);
        return Manifest.published(m.version(), m.books(), m.token(), m.publishedBy(), m.publishedAt(),
                Optional.of(new IndexArtifact(location, sha256, bytes.length)));
    }
}
