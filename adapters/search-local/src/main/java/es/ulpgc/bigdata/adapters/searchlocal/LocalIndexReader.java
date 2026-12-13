package es.ulpgc.bigdata.adapters.searchlocal;

import com.mongodb.MongoException;
import com.mongodb.MongoGridFSException;
import es.ulpgc.bigdata.core.application.port.IndexReader;
import es.ulpgc.bigdata.core.application.search.VersionLoader;
import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.error.IndexUnavailableException;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.IndexSnapshot;
import es.ulpgc.bigdata.core.domain.index.Manifest;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Design A reader (DP-04): a complete local copy of the index. To load a version it
 * <ol>
 *   <li>downloads the artifact of the manifest to a temporary file, computing its sha256;</li>
 *   <li>checks size and sha256 BEFORE reading anything from it; only a verified file gets its final
 *       name, so a restart can trust what it finds (and checks it again anyway);</li>
 *   <li>reads it whole into memory, checking that its books are the manifest's;</li>
 *   <li>swaps the snapshot with one volatile write. The previous version stays readable, so a
 *       query that started before the swap can finish.</li>
 * </ol>
 * If any step fails, the version being served does not change: it never serves half a version.
 */
public final class LocalIndexReader implements IndexReader, VersionLoader {

    private record Serving(LoadedVersion current, LoadedVersion previous) {
    }

    private final ArtifactStore store;
    private final Path directory;
    private volatile Serving serving;

    /** @param directory INDEX_DIR, of this worker only: two workers must not share it */
    public LocalIndexReader(ArtifactStore store, Path directory) {
        this.store = Objects.requireNonNull(store, "store");
        this.directory = Objects.requireNonNull(directory, "directory");
    }

    @Override
    public synchronized void load(Manifest manifest) {
        LoadedVersion loaded;
        if (manifest.version() == 0) {
            loaded = LoadedVersion.empty(manifest);
        } else {
            IndexArtifact artifact = manifest.artifact().orElseThrow(() -> new IndexUnavailableException(
                    "version " + manifest.version() + " has no artifact: was it published by design B?"));
            loaded = read(manifest, artifact);
        }
        Serving before = serving;
        serving = new Serving(loaded, before == null ? null : before.current);
    }

    private LoadedVersion read(Manifest manifest, IndexArtifact artifact) {
        Path file = directory.resolve("v" + manifest.version() + "-"
                + artifact.sha256().substring(Digests.PREFIX.length(), Digests.PREFIX.length() + 12) + ".idx.gz");
        try {
            Files.createDirectories(directory);
            if (!isIntact(file, artifact)) {
                download(artifact, file);
            }
            LoadedVersion loaded;
            try (InputStream in = Files.newInputStream(file)) {
                loaded = LoadedVersion.parse(in, manifest);
            }
            deleteAllBut(file);
            return loaded;
        } catch (MongoGridFSException e) {          // chunks missing: damaged, waiting will not fix it
            throw new IndexUnavailableException("artifact " + artifact.location() + " is damaged in GridFS", e);
        } catch (MongoException e) {
            throw new StorageUnavailableException("MongoDB", e);
        } catch (IOException e) {
            throw new StorageUnavailableException("index artifact of version " + manifest.version(), e);
        }
    }

    private void download(IndexArtifact artifact, Path file) throws IOException {
        Path partial = file.resolveSibling(file.getFileName() + ".part");
        try {
            MessageDigest sha256 = sha256();
            try (InputStream in = new DigestInputStream(store.open(artifact), sha256);
                 OutputStream out = Files.newOutputStream(partial)) {
                in.transferTo(out);
            }
            String actual = Digests.PREFIX + HexFormat.of().formatHex(sha256.digest());
            if (Files.size(partial) != artifact.bytes() || !actual.equals(artifact.sha256())) {
                throw new IndexUnavailableException("artifact " + artifact.location() + " is damaged: "
                        + Files.size(partial) + " bytes with " + actual + ", expected " + artifact.bytes()
                        + " with " + artifact.sha256());
            }
            Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private static boolean isIntact(Path file, IndexArtifact artifact) throws IOException {
        if (!Files.exists(file) || Files.size(file) != artifact.bytes()) {
            return false;
        }
        MessageDigest sha256 = sha256();
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), sha256)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return artifact.sha256().equals(Digests.PREFIX + HexFormat.of().formatHex(sha256.digest()));
    }

    /** The versions in memory do not need their files; only the newest helps a restart. */
    private void deleteAllBut(Path keep) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "v*.idx.gz")) {
            for (Path file : files) {
                if (!file.equals(keep)) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);       // every JDK has it
        }
    }

    @Override
    public Optional<IndexSnapshot> current() {
        Serving now = serving;
        return now == null ? Optional.empty() : Optional.of(now.current.snapshot());
    }

    @Override
    public Map<String, List<BookId>> postings(IndexSnapshot snapshot, Set<String> terms) {
        LoadedVersion version = find(snapshot);
        Map<String, List<BookId>> result = new LinkedHashMap<>();
        terms.forEach(term -> result.put(term, version.postings().getOrDefault(term, List.of())));
        return result;
    }

    @Override
    public Map<BookId, BookMetadata> books(IndexSnapshot snapshot) {
        return find(snapshot).books();
    }

    private LoadedVersion find(IndexSnapshot snapshot) {
        Serving now = serving;
        if (now != null && now.current.snapshot().equals(snapshot)) {
            return now.current;
        }
        if (now != null && now.previous != null && now.previous.snapshot().equals(snapshot)) {
            return now.previous;
        }
        throw new IndexUnavailableException("version " + snapshot.version() + " is not loaded");
    }
}
