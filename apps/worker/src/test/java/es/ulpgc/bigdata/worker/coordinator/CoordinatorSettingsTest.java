package es.ulpgc.bigdata.worker.coordinator;

import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.worker.ConfigException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CoordinatorSettingsTest {

    @Test
    void seedBooksTakesIdsAndRangesOnce() {
        assertEquals(List.of(new BookId(1), new BookId(2), new BookId(3), new BookId(1342)),
                CoordinatorSettings.books(" 1-3, 1342 ,2,"));
    }

    @Test
    void byDefaultItOnlyRequeues() {
        assertEquals(new CoordinatorSettings(List.of(), Duration.ofSeconds(10), Duration.ofSeconds(15)),
                CoordinatorSettings.fromEnv(Map.of()));
    }

    @Test
    void aWrongSeedNamesItsVariable() {
        for (String bad : List.of("abc", "5-1", "1-2-3", "0", "1-2000000")) {
            ConfigException e = assertThrows(ConfigException.class,
                    () -> CoordinatorSettings.fromEnv(Map.of("SEED_BOOKS", bad)), bad);
            assertEquals("SEED_BOOKS", e.variable());
        }
    }
}
