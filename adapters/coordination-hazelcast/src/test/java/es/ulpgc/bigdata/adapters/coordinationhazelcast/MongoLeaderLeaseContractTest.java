package es.ulpgc.bigdata.adapters.coordinationhazelcast;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import es.ulpgc.bigdata.core.application.contract.LeaderLeaseContract;
import es.ulpgc.bigdata.core.application.fake.MutableClock;
import es.ulpgc.bigdata.core.application.port.LeaderLease;
import es.ulpgc.bigdata.core.domain.lease.FencingToken;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** The contract of the fake against a real MongoDB, plus what only a store can do; skipped without MONGO_URI. */
@EnabledIfEnvironmentVariable(named = "MONGO_URI", matches = ".+")
class MongoLeaderLeaseContractTest extends LeaderLeaseContract {

    private static MongoClient client;
    private static MongoDatabase database;

    @BeforeAll
    static void connect() {
        client = MongoClients.create(System.getenv("MONGO_URI"));
        database = client.getDatabase("leader_lease_test_" + UUID.randomUUID().toString().substring(0, 8));
    }

    @AfterAll
    static void drop() {
        database.drop();
        client.close();
    }

    @Override
    protected LeaderLease newLease(MutableClock clock, Duration ttl) {
        database.getCollection(MongoLeaderLease.COLLECTION).drop();
        return new MongoLeaderLease(database, clock, ttl);
    }

    /** ADR 0003: the token lives in MongoDB, so restarting every worker never hands out an old one. */
    @Test
    void aRestartedNodeNeverGetsAnOldToken() {
        FencingToken before = lease.tryAcquire(ROLE, NODE_1).orElseThrow();
        lease.release(before);

        LeaderLease afterRestart = new MongoLeaderLease(database, clock, TTL);

        assertTrue(afterRestart.tryAcquire(ROLE, NODE_2).orElseThrow().isNewerThan(before));
    }
}
