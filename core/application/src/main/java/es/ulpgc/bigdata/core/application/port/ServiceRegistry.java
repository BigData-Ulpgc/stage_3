package es.ulpgc.bigdata.core.application.port;

import es.ulpgc.bigdata.core.domain.cluster.ServiceInstance;

/**
 * Announces this worker's web services to the discovery mechanism (statement §3.3). Owner:
 * Daniel P. (DP-06). Adapter: registry-consul. The gateway routes only to instances that are
 * registered AND ready.
 *
 * <p>Ready must tell the truth (plan §10): a search worker without the current index version, or
 * without the stores it reads, is not ready, and leaves the pool instead of answering wrong.
 */
public interface ServiceRegistry {

    /** Registers the instance, NOT ready. Idempotent: registering again keeps one entry. */
    void register(ServiceInstance self);

    /**
     * Changes the readiness of the registered instance.
     *
     * @param reason why, for the routing trace (e.g. "index version 42 loaded")
     * @throws IllegalStateException nothing is registered
     */
    void setReady(boolean ready, String reason);

    /** Leaves the pool at once (orderly stop). Idempotent. */
    void deregister();
}
