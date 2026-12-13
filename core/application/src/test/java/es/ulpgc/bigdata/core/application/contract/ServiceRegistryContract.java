package es.ulpgc.bigdata.core.application.contract;

import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract of {@link ServiceRegistry}. The adapter's test says how to look at what the registry
 * shows the gateway: is the instance in the catalogue, and is it routable.
 */
public abstract class ServiceRegistryContract<R extends ServiceRegistry> {

    protected static final ServiceInstance SELF =
            new ServiceInstance(new NodeId("node-1"), "search", "10.0.0.11", 8080);

    protected R registry;

    protected abstract R newRegistry();

    /** Is the instance in the catalogue (ready or not)? */
    protected abstract boolean isRegistered(R registry, ServiceInstance instance);

    /** Would the gateway send it traffic (registered AND ready)? */
    protected abstract boolean isRoutable(R registry, ServiceInstance instance);

    @BeforeEach
    void createRegistry() {
        registry = newRegistry();
    }

    @Test
    void aNewInstanceIsRegisteredButNotRoutable() {
        registry.register(SELF);

        assertTrue(isRegistered(registry, SELF));
        assertFalse(isRoutable(registry, SELF));
    }

    @Test
    void readinessTurnsRoutingOnAndOff() {
        registry.register(SELF);

        registry.setReady(true, "index version 1 loaded");
        assertTrue(isRoutable(registry, SELF));

        registry.setReady(false, "index version 2 not loaded");
        assertFalse(isRoutable(registry, SELF));
        assertTrue(isRegistered(registry, SELF));
    }

    @Test
    void registeringAgainIsHarmless() {
        registry.register(SELF);
        registry.register(SELF);
        registry.setReady(true, "loaded");

        assertTrue(isRoutable(registry, SELF));
    }

    @Test
    void deregisteringLeavesThePool() {
        registry.register(SELF);
        registry.setReady(true, "loaded");

        registry.deregister();

        assertFalse(isRegistered(registry, SELF));
        assertFalse(isRoutable(registry, SELF));
        assertDoesNotThrow(() -> registry.deregister());
    }

    @Test
    void readinessNeedsARegistration() {
        assertThrows(IllegalStateException.class, () -> registry.setReady(true, "loaded"));
    }
}
