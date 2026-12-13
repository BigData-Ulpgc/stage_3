package es.ulpgc.bigdata.adapters.sourcelocal;

import es.ulpgc.bigdata.core.application.contract.BookSourceContract;
import es.ulpgc.bigdata.core.application.port.BookSource;
import es.ulpgc.bigdata.core.domain.book.BookId;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** The same contract as the fake: a folder with one pg&lt;id&gt;.txt per book. */
class LocalFileSourceContractTest extends BookSourceContract {

    @TempDir
    Path dir;

    @Override
    protected BookSource sourceWith(Map<BookId, String> texts) {
        texts.forEach(this::write);
        return new LocalFileSource(dir);
    }

    private void write(BookId id, String text) {
        try {
            Files.writeString(dir.resolve("pg" + id + ".txt"), text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
