package es.ulpgc.bigdata.adapters.searchlocal;

import es.ulpgc.bigdata.core.application.contract.IndexReaderContract;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalIndexReaderTest extends IndexReaderContract {

    @TempDir
    Path dir;

    final Map<String, byte[]> stored = new HashMap<>();
    int downloads;
    final ArtifactStore store = artifact -> {
        downloads++;
        return new ByteArrayInputStream(stored.get(artifact.location()));
    };

    @Override
    protected IndexReader emptyReader() {
        return new LocalIndexReader(store, dir);
    }

    @Override
    protected IndexReader readerServing(Manifest manifest, List<IndexedBook> written) {
        LocalIndexReader reader = new LocalIndexReader(store, dir);
        reader.load(manifest.version() == 0 ? manifest : publish(manifest, written));
        return reader;
    }

    Manifest publish(Manifest manifest, List<IndexedBook> written) {
        try {
            byte[] bytes = TestArtifacts.encode(manifest, written);
            String location = "file-" + manifest.version();
            stored.put(location, bytes);
            return TestArtifacts.with(manifest, location, bytes);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static final List<IndexedBook> BOOKS = List.of(book(1, "en", "whale"), book(2, "en", "whale", "sea"));

    @Test
    void aDamagedArtifactIsNeverServedAndTheOldVersionStays() {
        LocalIndexReader reader = (LocalIndexReader) readerServing(manifest(1, 1), BOOKS);
        Manifest v2 = publish(manifest(2, 1, 2), BOOKS);
        stored.get("file-2")[20] ^= 1;

        IndexUnavailableException e = assertThrows(IndexUnavailableException.class, () -> reader.load(v2));

        assertTrue(e.getMessage().contains("damaged"), e.getMessage());
        assertEquals(1, reader.current().orElseThrow().version());
        assertEquals(1, files().size(), "no .part nor damaged file left: " + files());
    }

    @Test
    void aTruncatedDownloadIsNeverServed() {
        Manifest v1 = publish(manifest(1, 1, 2), BOOKS);
        stored.put("file-1", Arrays.copyOf(stored.get("file-1"), 30));
        LocalIndexReader reader = new LocalIndexReader(store, dir);

        assertThrows(IndexUnavailableException.class, () -> reader.load(v1));
        assertEquals(Optional.empty(), reader.current());
    }

    @Test
    void aStoreThatFailsHalfWayIsAnOutageAndTheNextTryWorks() {
        Manifest v1 = publish(manifest(1, 1, 2), BOOKS);
        boolean[] broken = {true};
        LocalIndexReader reader = new LocalIndexReader(artifact -> !broken[0] ? store.open(artifact)
                : new InputStream() {
                    @Override
                    public int read() throws IOException {
                        throw new IOException("connection reset");
                    }
                }, dir);

        assertThrows(StorageUnavailableException.class, () -> reader.load(v1));
        broken[0] = false;
        reader.load(v1);
        assertEquals(1, reader.current().orElseThrow().version());
    }

    @Test
    void anArtifactOfOtherBooksIsRejectedEvenIfItsChecksumMatches() throws Exception {
        byte[] bytes = TestArtifacts.encode(manifest(1, 1), BOOKS);
        stored.put("file", bytes);
        LocalIndexReader reader = new LocalIndexReader(store, dir);

        assertThrows(IndexUnavailableException.class,
                () -> reader.load(TestArtifacts.with(manifest(1, 1, 2), "file", bytes)));
    }

    @Test
    void theContentIsCheckedLineByLine() throws Exception {
        Manifest m = manifest(1, 1);
        String book = "{\"id\": 1}\n";
        for (String bad : List.of(
                "{\"format\": 2, \"version\": 1, \"books\": 1, \"terms\": 0}\n" + book,
                "{\"format\": 1, \"version\": 9, \"books\": 1, \"terms\": 0}\n" + book,
                "{\"format\": 1, \"version\": 1, \"books\": 1, \"terms\": 2}\n" + book + "sea\t1\n",
                "{\"format\": 1, \"version\": 1, \"books\": 1, \"terms\": 1}\n" + book + "sea\t2\n",
                "{\"format\": 1, \"version\": 1, \"books\": 1, \"terms\": 1}\n" + book + "sea\t1 1\n",
                "{\"format\": 1, \"version\": 1, \"books\": 1, \"terms\": 0}\n" + book + "sea\t1\n",
                "not json\n")) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            try (java.util.zip.GZIPOutputStream gzip = new java.util.zip.GZIPOutputStream(out)) {
                gzip.write(bad.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            stored.put("bad", out.toByteArray());
            assertThrows(IndexUnavailableException.class, () -> new LocalIndexReader(store, dir)
                    .load(TestArtifacts.with(m, "bad", out.toByteArray())), bad);
        }
    }

    @Test
    void aVersionWithoutArtifactIsNotOfThisDesign() {
        assertThrows(IndexUnavailableException.class,
                () -> new LocalIndexReader(store, dir).load(manifest(1, 1)));
    }

    @Test
    void aQueryThatStartedBeforeASwapCanFinish() {
        LocalIndexReader reader = (LocalIndexReader) readerServing(manifest(1, 1), BOOKS);
        IndexSnapshot v1 = reader.current().orElseThrow();
        reader.load(publish(manifest(2, 1, 2), BOOKS));

        assertEquals(List.of(new BookId(1)), reader.postings(v1, Set.of("whale")).get("whale"));
        reader.load(publish(manifest(3, 2), BOOKS));
        assertThrows(IndexUnavailableException.class, () -> reader.postings(v1, Set.of("whale")));
    }

    @Test
    void aRestartReusesTheVerifiedFileAndOnlyTheNewestIsKept() throws Exception {
        LocalIndexReader reader = (LocalIndexReader) readerServing(manifest(1, 1), BOOKS);
        Manifest v2 = publish(manifest(2, 1, 2), BOOKS);
        reader.load(v2);
        assertEquals(1, files().size());
        assertEquals(2, downloads);

        new LocalIndexReader(store, dir).load(v2);
        assertEquals(2, downloads, "the file on disk is intact: not downloaded again");

        Files.write(files().get(0), new byte[(int) Files.size(files().get(0))]);
        new LocalIndexReader(store, dir).load(v2);
        assertEquals(3, downloads, "a damaged file on disk is downloaded again");
    }

    /** FB-2: a replica that loads V later, after other versions exist, sees exactly the same V. */
    @Test
    void twoReplicasAtTheSameVersionHaveTheSameDigestAndBooks() throws Exception {
        Manifest v1 = publish(manifest(1, 1), BOOKS);
        Manifest v2 = publish(manifest(2, 1, 2), BOOKS);
        LocalIndexReader early = new LocalIndexReader(store, dir.resolve("early"));
        early.load(v1);
        early.load(v2);
        LocalIndexReader late = new LocalIndexReader(store, dir.resolve("late"));
        late.load(v2);

        assertEquals(early.current(), late.current());
        IndexSnapshot snapshot = late.current().orElseThrow();
        assertEquals(early.books(snapshot), late.books(snapshot));
    }

    @Test
    void unknownMetadataSurvivesAsNull() {
        IndexedBook unknown = new IndexedBook(new BookMetadata(new BookId(9), null, null, null, null, null, null),
                Set.of("sea"));
        IndexReader reader = readerServing(manifest(1, 9), List.of(unknown));
        assertEquals(unknown.metadata(), reader.books(reader.current().orElseThrow()).get(new BookId(9)));
    }

    List<Path> files() {
        try (Stream<Path> files = Files.list(dir)) {
            return files.toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
