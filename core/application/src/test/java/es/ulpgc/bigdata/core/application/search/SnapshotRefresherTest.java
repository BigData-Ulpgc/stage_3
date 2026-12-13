package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.application.fake.InMemoryIndexReader;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotRefresherTest {

    final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T10:00:00Z"));
    final InMemoryIndexReader reader = new InMemoryIndexReader();
    Manifest current = version(1);
    RuntimeException storeFails;
    RuntimeException loadFails;
    int loads;
    final SnapshotRefresher refresher = new SnapshotRefresher(() -> {
        if (storeFails != null) {
            throw storeFails;
        }
        return current;
    }, reader, manifest -> {
        if (loadFails != null) {
            throw loadFails;
        }
        loads++;
        reader.serve(manifest, List.of());
    }, clock);

    static Manifest version(long version) {
        return Manifest.published(version, List.of(), 1, new NodeId("n"), Instant.EPOCH, Optional.empty());
    }

    @Test
    void loadsEachVersionOnce() {
        refresher.refresh();
        refresher.refresh();
        assertEquals(1, loads);
        current = version(2);
        refresher.refresh();
        assertEquals(2, reader.current().orElseThrow().version());
        assertNull(refresher.status().behindSince());
    }

    @Test
    void anOlderVersionFromALaggingSecondaryIsIgnored() {
        current = version(5);
        refresher.refresh();
        current = version(4);
        refresher.refresh();
        assertEquals(5, reader.current().orElseThrow().version());
    }

    @Test
    void aFailedLoadKeepsTheVersionAndSaysSinceWhenItIsBehind() {
        refresher.refresh();
        loadFails = new StorageUnavailableException("gridfs");
        current = version(2);
        Instant seen = clock.instant();
        refresher.refresh();
        clock.advance(Duration.ofSeconds(5));
        current = version(3);
        refresher.refresh();

        assertEquals(1, reader.current().orElseThrow().version());
        assertEquals(seen, refresher.status().behindSince());
        assertEquals(3L, refresher.status().currentVersion());
        assertTrue(refresher.status().loadError().contains("gridfs"));
    }

    @Test
    void catchingUpPartOfTheWayCountsFromTheNextMissingVersion() {
        refresher.refresh();
        loadFails = new StorageUnavailableException("gridfs");
        current = version(2);
        refresher.refresh();
        clock.advance(Duration.ofSeconds(20));
        current = version(3);
        refresher.refresh();
        Instant v3 = clock.instant();
        reader.serve(version(2), List.of());
        assertEquals(v3, refresher.status().behindSince());
    }

    @Test
    void aStoreThatDoesNotAnswerIsNotConfirmed() {
        refresher.refresh();
        Instant confirmed = refresher.status().confirmedAt();
        clock.advance(Duration.ofSeconds(40));
        storeFails = new StorageUnavailableException("MongoDB");
        refresher.refresh();
        assertEquals(confirmed, refresher.status().confirmedAt());
        assertTrue(refresher.status().storeError().contains("MongoDB"));
        storeFails = null;
        refresher.refresh();
        assertNull(refresher.status().storeError());
    }

    @Test
    void startedItPollsByItself() throws Exception {
        refresher.start(Duration.ofMillis(20));
        for (int i = 0; i < 200 && reader.current().isEmpty(); i++) {
            Thread.sleep(10);
        }
        refresher.close();
        assertNotNull(refresher.status().confirmedAt());
        assertEquals(1, reader.current().orElseThrow().version());
    }
}
