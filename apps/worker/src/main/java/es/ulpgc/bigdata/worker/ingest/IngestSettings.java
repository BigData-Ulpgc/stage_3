package es.ulpgc.bigdata.worker.ingest;

import es.ulpgc.bigdata.worker.ConfigException;
import es.ulpgc.bigdata.worker.Env;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The settings of the role {@code ingest}.
 *
 * @param source    BOOK_SOURCE: where the books come from
 * @param sourceDir BOOK_SOURCE_DIR: the folder of {@code pg<id>.txt} files; only for {@code local}
 * @param threads   INGEST_THREADS: books this worker ingests at the same time
 */
public record IngestSettings(Source source, Optional<Path> sourceDir, int threads) {

    public enum Source {
        /** Project Gutenberg, with its throttling. */
        GUTENBERG,
        /** A folder of downloaded books: experiments without depending on Gutenberg. */
        LOCAL
    }

    public static IngestSettings fromEnv(Map<String, String> env) {
        Source source = source(Env.text(env, "BOOK_SOURCE", "gutenberg"));
        Optional<Path> dir = source == Source.LOCAL
                ? Optional.of(Path.of(Env.text(env, "BOOK_SOURCE_DIR", null)))
                : Optional.empty();
        return new IngestSettings(source, dir, Env.number(env, "INGEST_THREADS", 2, 1, 64));
    }

    private static Source source(String value) {
        try {
            return Source.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ConfigException("BOOK_SOURCE", "unknown source '" + value + "'; expected gutenberg or local");
        }
    }
}
