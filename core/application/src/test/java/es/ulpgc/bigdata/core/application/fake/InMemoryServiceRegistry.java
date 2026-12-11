package es.ulpgc.bigdata.core.application.fake;

import es.ulpgc.bigdata.core.application.port.ServiceRegistry;
import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The registry of one worker in memory, with the history of changes (the routing trace). */
public final class InMemoryServiceRegistry implements ServiceRegistry {

    private ServiceInstance registered;
    private boolean ready;
    private final List<String> history = new ArrayList<>();

    @Override
    public synchronized void register(ServiceInstance self) {
        registered = self;
        ready = false;
        history.add("register " + self.id());
    }

    @Override
    public synchronized void setReady(boolean ready, String reason) {
        if (registered == null) {
            throw new IllegalStateException("setReady before register");
        }
        this.ready = ready;
        history.add((ready ? "ready " : "not ready ") + reason);
    }

    @Override
    public synchronized void deregister() {
        if (registered != null) {
            history.add("deregister " + registered.id());
        }
        registered = null;
        ready = false;
    }

    public synchronized Optional<ServiceInstance> registered() {
        return Optional.ofNullable(registered);
    }

    public synchronized boolean isReady() {
        return registered != null && ready;
    }

    public synchronized List<String> history() {
        return List.copyOf(history);
    }
}
