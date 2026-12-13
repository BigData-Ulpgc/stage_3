package es.ulpgc.bigdata.adapters.sourcelocal;

import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.error.BookNotFoundException;
import es.ulpgc.bigdata.core.domain.error.SourceUnavailableException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * The offline counterpart of the Gutenberg source: reads {@code <dir>/pg<id>.txt}, named like the
 * last part of the download URL (stage_1/sample_dataset/raw and the synthetic dataset of DR-16).
 * Migrated from Stage 2 unchanged but for the types of the core.
 *
 * <p>It returns the text untouched (\r\n included), so everything after the fetch runs exactly
 * as online: ingestion benchmarks do not depend on the network and spare Gutenberg 100,000
 * downloads. A missing file is {@link BookNotFoundException} (like a 404); any other read error
 * is {@link SourceUnavailableException} (like a network failure).
 */
public final class LocalFileSource implements BookSource {

    private final Path dir;

    /**
     * @throws IllegalArgumentException {@code dir} is not a directory or has no {@code pg<id>.txt}
     *         at all. Checked at start-up: a wrong folder would make every book "not found", a
     *         permanent error, and send them all to FAILED. In Docker a bind mount of a host folder
     *         that does not exist creates it empty instead of failing.
     */
    public LocalFileSource(Path dir) {
        this.dir = Objects.requireNonNull(dir, "dir");
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("local book folder " + dir.toAbsolutePath() + " is not a directory");
        }
        if (!hasAnyBook(dir)) {
            throw new IllegalArgumentException("local book folder " + dir.toAbsolutePath()
                    + " has no pg<id>.txt file (empty, or the wrong folder)");
        }
    }

    @Override
    public String fetch(BookId id) {
        Path file = dir.resolve("pg" + id + ".txt");
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            throw new BookNotFoundException(id, e);
        } catch (IOException e) {
            throw new SourceUnavailableException(id, "cannot read " + file + ": " + e, e);
        }
    }

    @Override
    public String describe() {
        return "local " + dir.toAbsolutePath();
    }

    /** Stops at the first pg&lt;id&gt;.txt: cheap also with 100,000 books. */
    private static boolean hasAnyBook(Path dir) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "pg*.txt")) {
            for (Path file : files) {
                if (file.getFileName().toString().matches("pg\\d+\\.txt")) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list the local book folder " + dir.toAbsolutePath(), e);
        }
    }
}
