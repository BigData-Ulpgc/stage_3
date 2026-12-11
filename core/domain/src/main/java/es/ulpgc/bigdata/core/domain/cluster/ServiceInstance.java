package es.ulpgc.bigdata.core.domain.cluster;

import java.util.Objects;

/**
 * One web-service instance as the registry and the gateway see it (statement §3.3): the worker
 * that runs it, the service name ("search", "ops"...) and where it listens. {@link #id()} is the
 * service id in the registry, unique in the cluster: one per service and worker.
 */
public record ServiceInstance(NodeId node, String service, String host, int port) {

    public ServiceInstance {
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(service, "service");
        Objects.requireNonNull(host, "host");
        if (!service.matches("[a-z][a-z0-9-]{0,30}")) {
            throw new IllegalArgumentException("invalid service name '" + service + "'");
        }
        if (host.isBlank()) {
            throw new IllegalArgumentException("host is blank");
        }
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
    }

    public String id() {
        return service + "-" + node.value();
    }
}
