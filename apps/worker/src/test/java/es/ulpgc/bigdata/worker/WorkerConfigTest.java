package es.ulpgc.bigdata.worker;

import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkerConfigTest {

    private static Map<String, String> env(String roles, String design) {
        Map<String, String> env = new HashMap<>();
        if (roles != null) {
            env.put("WORKER_ROLES", roles);
        }
        if (design != null) {
            env.put("DESIGN", design);
        }
        return env;
    }

    private static WorkerConfig read(Map<String, String> env) {
        return WorkerConfig.fromEnv(env, () -> "lab-pc07");
    }

    private static ConfigException failure(Map<String, String> env) {
        return assertThrows(ConfigException.class, () -> read(env));
    }

    @Test
    void readsAnyCombinationOfRolesAndTheDesign() {
        WorkerConfig config = read(env("search, Ingest", "b"));

        assertEquals(EnumSet.of(WorkerRole.INGEST, WorkerRole.SEARCH), config.roles());
        assertEquals(Design.B, config.design());
        assertTrue(config.has(WorkerRole.SEARCH));
        assertFalse(config.has(WorkerRole.INDEX));
        assertEquals("ingest,search", config.rolesAsConfig());
    }

    @Test
    void acceptsAllRolesAtOnce() {
        WorkerConfig config = read(env("ingest,index,search,coordinator", "A"));

        assertEquals(EnumSet.allOf(WorkerRole.class), config.roles());
    }

    @Test
    void nodeIdDefaultsToTheHostname() {
        assertEquals(new NodeId("lab-pc07"), read(env("index", "A")).nodeId());
    }

    @Test
    void explicitNodeIdWinsOverTheHostname() {
        Map<String, String> env = env("index", "A");
        env.put("NODE_ID", "node-2");

        assertEquals(new NodeId("node-2"), read(env).nodeId());
    }

    @Test
    void anInvalidHostnameAsksForNodeId() {
        ConfigException e = assertThrows(ConfigException.class,
                () -> WorkerConfig.fromEnv(env("index", "A"), () -> "bad host"));

        assertEquals("NODE_ID", e.variable());
        assertTrue(e.getMessage().contains("set NODE_ID"), e.getMessage());
    }

    @Test
    void anUnknownHostnameWithoutNodeIdIsAnError() {
        ConfigException e = assertThrows(ConfigException.class,
                () -> WorkerConfig.fromEnv(env("index", "A"), () -> null));

        assertEquals("NODE_ID", e.variable());
    }

    @Test
    void rolesAreRequired() {
        ConfigException e = failure(env(null, "A"));

        assertEquals("WORKER_ROLES", e.variable());
        assertTrue(e.getMessage().startsWith("WORKER_ROLES:"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"  ", "ingest,,search", "ingest,", "crawl", "search,index,search"})
    void invalidRolesNameTheVariable(String roles) {
        assertEquals("WORKER_ROLES", failure(env(roles, "A")).variable());
    }

    @Test
    void unknownRoleListsTheValidOnes() {
        String message = failure(env("crawl", "A")).getMessage();

        assertTrue(message.contains("'crawl'") && message.contains("coordinator"), message);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "C", "AB"})
    void invalidDesignNamesTheVariable(String design) {
        assertEquals("DESIGN", failure(env("search", design)).variable());
    }

    @Test
    void designIsRequired() {
        assertEquals("DESIGN", failure(env("search", null)).variable());
    }

    @Test
    void theRolesCannotBeChangedAfterReading() {
        WorkerConfig config = read(env("search", "A"));

        assertThrows(UnsupportedOperationException.class, () -> config.roles().add(WorkerRole.INDEX));
    }
}
