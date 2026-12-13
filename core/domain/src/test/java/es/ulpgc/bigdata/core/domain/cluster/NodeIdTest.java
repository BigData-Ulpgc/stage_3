package es.ulpgc.bigdata.core.domain.cluster;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NodeIdTest {

    @ParameterizedTest
    @ValueSource(strings = {"node-1", "lab-pc07.ulpgc.es", "w_2", "A"})
    void acceptsHostnamesAndSimpleNames(String value) {
        assertEquals(value, new NodeId(value).toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "-node", "node 1", "node/1", "nodé"})
    void rejectsValuesThatCannotBeUsedAsIdentifiers(String value) {
        assertThrows(IllegalArgumentException.class, () -> new NodeId(value));
    }

    @Test
    void rejectsMoreThan63Characters() {
        assertThrows(IllegalArgumentException.class, () -> new NodeId("n".repeat(64)));
    }

    @Test
    void rejectsNull() {
        assertThrows(NullPointerException.class, () -> new NodeId(null));
    }
}
