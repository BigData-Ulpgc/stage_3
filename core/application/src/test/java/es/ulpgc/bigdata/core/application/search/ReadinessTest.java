package es.ulpgc.bigdata.core.application.search;

import es.ulpgc.bigdata.core.application.fake.InMemoryIndexReader;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;
import es.ulpgc.bigdata.core.domain.error.StorageUnavailableException;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReadinessTest {

    final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T10:00:00Z"));
    final InMemoryIndexReader reader = new InMemoryIndexReader();
    Manifest current = SnapshotRefresherTest.version(1);
    boolean storeDown;
    boolean loadFails;
    Optional<String> clusterProblem = Optional.empty();
    final SnapshotRefresher refresher = new SnapshotRefresher(() -> {
        if (storeDown) {
            throw new StorageUnavailableException("MongoDB");
        }
        return current;
    }, reader, manifest -> {
        if (loadFails) {
            throw new StorageUnavailableException("gridfs");
        }
        reader.serve(manifest, List.of());
    }, clock);
    final ReadinessCheck check = new ReadinessCheck(reader, refresher, Optional.of(() -> clusterProblem),
            Duration.ofSeconds(30), clock);

    @Test
    void nothingLoadedIsNotReady() {
        Readiness before = check.evaluate();
        assertFalse(before.ready());
        assertNull(before.indexVersion());
        assertEquals("none", before.checks().get("index"));

        loadFails = true;
        refresher.refresh();
        Readiness loading = check.evaluate();
        assertEquals(1L, loading.currentVersion());
        assertEquals("loading", loading.checks().get("index"));
        assertTrue(loading.reasons().get(0).contains("version 1 not loaded yet"), loading.reasons().toString());
    }

    @Test
    void theCurrentVersionLoadedIsReady() {
        refresher.refresh();
        Readiness now = check.evaluate();
        assertTrue(now.ready(), now.reasons().toString());
        assertEquals(1L, now.indexVersion());
        assertEquals(current.booksDigest(), now.snapshotDigest());
    }

    @Test
    void aWorkerThatDoesNotCatchUpLeavesThePoolAfterTheGrace() {
        refresher.refresh();
        loadFails = true;
        current = SnapshotRefresherTest.version(2);
        refresher.refresh();
        clock.advance(Duration.ofSeconds(30));
        refresher.refresh();
        assertTrue(check.evaluate().ready());
        clock.advance(Duration.ofSeconds(1));
        refresher.refresh();
        Readiness stale = check.evaluate();
        assertFalse(stale.ready());
        assertEquals("stale", stale.checks().get("index"));
        loadFails = false;
        refresher.refresh();
        assertTrue(check.evaluate().ready());
    }

    @Test
    void aShortOutageOfMongoDoesNotEmptyThePoolALongOneDoes() {
        refresher.refresh();
        storeDown = true;
        clock.advance(Duration.ofSeconds(15));
        refresher.refresh();
        assertTrue(check.evaluate().ready());
        clock.advance(Duration.ofSeconds(16));
        refresher.refresh();
        assertFalse(check.evaluate().ready());
        assertEquals("unavailable", check.evaluate().checks().get("mongodb"));
    }

    @Test
    void theClusterWithoutQuorumIsNotReady() {
        refresher.refresh();
        clusterProblem = Optional.of("hazelcast cluster has 1 member(s), needs 2");
        assertEquals(List.of(clusterProblem.get()), check.evaluate().reasons());
    }

    @Test
    void designADoesNotLookAtHazelcast() {
        refresher.refresh();
        Readiness a = new ReadinessCheck(reader, refresher, Optional.empty(), Duration.ofSeconds(30), clock).evaluate();
        assertEquals("not_used", a.checks().get("hazelcast"));
        assertTrue(a.ready());
    }

    // ---------------------------------------------------------------- monitor

    final List<String> calls = new ArrayList<>();
    boolean registryDown;
    final ServiceRegistry registry = new ServiceRegistry() {
        @Override
        public void register(ServiceInstance self) {
            call("register");
        }

        @Override
        public void setReady(boolean ready, String reason) {
            call("ready=" + ready);
        }

        @Override
        public void deregister() {
            call("deregister");
        }

        private void call(String what) {
            if (registryDown) {
                throw new StorageUnavailableException("Consul");
            }
            calls.add(what);
        }
    };
    final ReadinessMonitor monitor = new ReadinessMonitor(registry,
            new ServiceInstance(new NodeId("n1"), "search", "10.0.0.1", 7070), check::evaluate);

    @Test
    void theMonitorAnnouncesChangesOnceAndReannouncesNowAndThen() {
        monitor.tick();
        monitor.tick();
        refresher.refresh();
        monitor.tick();
        assertEquals(List.of("register", "ready=false", "ready=true"), calls);
        for (int i = 0; i < ReadinessMonitor.REANNOUNCE; i++) {
            monitor.tick();
        }
        assertEquals(List.of("register", "ready=false", "ready=true", "ready=true"), calls);
        monitor.close();
        assertEquals("deregister", calls.get(calls.size() - 1));
    }

    @Test
    void aRegistryThatIsDownIsTriedAgain() {
        registryDown = true;
        monitor.tick();
        registryDown = false;
        refresher.refresh();
        monitor.tick();
        assertEquals(List.of("register", "ready=true"), calls);
    }
}
