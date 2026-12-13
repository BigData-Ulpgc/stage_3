package es.ulpgc.bigdata.worker.ingest;

import es.ulpgc.bigdata.worker.ConfigException;
import es.ulpgc.bigdata.worker.CoordinationSettings;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IngestSettingsTest {

    @Test
    void byDefaultTwoThreadsDownloadFromGutenberg() {
        assertEquals(new IngestSettings(IngestSettings.Source.GUTENBERG, Optional.empty(), 2),
                IngestSettings.fromEnv(Map.of()));
    }

    @Test
    void aLocalSourceReadsItsFolder() {
        IngestSettings settings = IngestSettings.fromEnv(Map.of("BOOK_SOURCE", "Local", "BOOK_SOURCE_DIR", "/data/books"));

        assertEquals(Optional.of(Path.of("/data/books")), settings.sourceDir());
    }

    @Test
    void aWrongValueNamesItsVariable() {
        for (Map<String, String> bad : List.of(Map.of("BOOK_SOURCE", "ftp"), Map.of("BOOK_SOURCE_DIR", "x",
                "BOOK_SOURCE", "local", "INGEST_THREADS", "0"), Map.of("INGEST_THREADS", "many"))) {
            ConfigException e = assertThrows(ConfigException.class, () -> IngestSettings.fromEnv(bad));
            assertEquals(bad.containsKey("INGEST_THREADS") ? "INGEST_THREADS" : "BOOK_SOURCE", e.variable());
        }
        assertEquals("BOOK_SOURCE_DIR", assertThrows(ConfigException.class,
                () -> IngestSettings.fromEnv(Map.of("BOOK_SOURCE", "local"))).variable());
    }

    @Test
    void theCoordinationSettingsHaveTheDefaultsOfTheContract() {
        assertEquals(new CoordinationSettings(Duration.ofSeconds(120), 3), CoordinationSettings.fromEnv(Map.of()));
        assertEquals("LEASE_SECONDS", assertThrows(ConfigException.class,
                () -> CoordinationSettings.fromEnv(Map.of("LEASE_SECONDS", "5"))).variable());
    }
}
