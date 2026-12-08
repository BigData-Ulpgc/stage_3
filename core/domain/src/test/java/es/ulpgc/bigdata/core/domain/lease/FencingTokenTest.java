package es.ulpgc.bigdata.core.domain.lease;

import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FencingTokenTest {

    private static final NodeId NODE = new NodeId("node-1");

    @Test
    void aHigherValueIsNewer() {
        FencingToken old = new FencingToken(LeaseRole.PUBLISHER, NODE, 3);
        FencingToken next = new FencingToken(LeaseRole.PUBLISHER, new NodeId("node-2"), 4);

        assertTrue(next.isNewerThan(old));
        assertFalse(old.isNewerThan(next));
    }

    @Test
    void tokensOfDifferentRolesCannotBeCompared() {
        FencingToken publisher = new FencingToken(LeaseRole.PUBLISHER, NODE, 3);
        FencingToken coordinator = new FencingToken(LeaseRole.COORDINATOR, NODE, 4);

        assertThrows(IllegalArgumentException.class, () -> coordinator.isNewerThan(publisher));
        assertThrows(IllegalArgumentException.class, () -> coordinator.requireRole(LeaseRole.PUBLISHER));
    }

    @Test
    void valuesStartAtOne() {
        assertThrows(IllegalArgumentException.class, () -> new FencingToken(LeaseRole.PUBLISHER, NODE, 0));
    }
}
