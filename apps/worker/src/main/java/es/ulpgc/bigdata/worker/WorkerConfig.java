package es.ulpgc.bigdata.worker;

import es.ulpgc.bigdata.core.domain.cluster.NodeId;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Identity, roles and design of this worker (plan §4.5), read once at start-up. An invalid value
 * stops the start with a message that names the variable, so a misconfigured machine never joins
 * the cluster doing something else than what was asked.
 *
 * <ul>
 *   <li>{@code NODE_ID}: identity of the worker; by default the hostname of the machine.</li>
 *   <li>{@code WORKER_ROLES}: comma-separated subset of ingest, index, search, coordinator.
 *       Required: a worker without roles would be a silent no-op.</li>
 *   <li>{@code DESIGN}: A or B. Required: the two designs must never be mixed by accident.</li>
 * </ul>
 */
public record WorkerConfig(NodeId nodeId, Set<WorkerRole> roles, Design design) {

    public static final String NODE_ID = "NODE_ID";
    public static final String WORKER_ROLES = "WORKER_ROLES";
    public static final String DESIGN = "DESIGN";

    public WorkerConfig {
        Objects.requireNonNull(nodeId, "nodeId");
        Objects.requireNonNull(design, "design");
        if (roles == null || roles.isEmpty()) {
            throw new ConfigException(WORKER_ROLES, "at least one role is needed");
        }
        roles = Collections.unmodifiableSet(EnumSet.copyOf(roles));
    }

    /**
     * Reads the configuration from the environment.
     *
     * @param env      the environment (System.getenv() in production, a map in the tests)
     * @param hostname where NODE_ID comes from when it is not set
     */
    public static WorkerConfig fromEnv(Map<String, String> env, Supplier<String> hostname) {
        return new WorkerConfig(nodeId(env, hostname), roles(env), design(env));
    }

    public boolean has(WorkerRole role) {
        return roles.contains(role);
    }

    /** The roles as they are written in WORKER_ROLES, in a fixed order. */
    public String rolesAsConfig() {
        return roles.stream().map(WorkerRole::configName).collect(Collectors.joining(","));
    }

    private static NodeId nodeId(Map<String, String> env, Supplier<String> hostname) {
        String explicit = trimmed(env.get(NODE_ID));
        String value = explicit != null ? explicit : trimmed(hostname.get());
        if (value == null) {
            throw new ConfigException(NODE_ID, "not set and the hostname is unknown");
        }
        try {
            return new NodeId(value);
        } catch (IllegalArgumentException e) {
            String from = explicit != null ? "" : " (taken from the hostname; set NODE_ID)";
            throw new ConfigException(NODE_ID, e.getMessage() + from);
        }
    }

    private static Set<WorkerRole> roles(Map<String, String> env) {
        String value = trimmed(env.get(WORKER_ROLES));
        if (value == null) {
            throw new ConfigException(WORKER_ROLES, "not set; expected a comma-separated subset of "
                    + validRoles());
        }
        EnumSet<WorkerRole> roles = EnumSet.noneOf(WorkerRole.class);
        for (String part : value.split(",", -1)) {
            String name = part.trim();
            if (name.isEmpty()) {
                throw new ConfigException(WORKER_ROLES, "empty role in '" + value + "'");
            }
            WorkerRole role = Arrays.stream(WorkerRole.values())
                    .filter(r -> r.configName().equals(name.toLowerCase(Locale.ROOT)))
                    .findFirst()
                    .orElseThrow(() -> new ConfigException(WORKER_ROLES,
                            "unknown role '" + name + "'; valid roles: " + validRoles()));
            if (!roles.add(role)) {
                throw new ConfigException(WORKER_ROLES, "role '" + name + "' is repeated");
            }
        }
        return roles;
    }

    private static Design design(Map<String, String> env) {
        String value = trimmed(env.get(DESIGN));
        if (value == null) {
            throw new ConfigException(DESIGN, "not set; expected A or B");
        }
        try {
            return Design.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ConfigException(DESIGN, "unknown design '" + value + "'; expected A or B");
        }
    }

    private static String validRoles() {
        return Arrays.stream(WorkerRole.values()).map(WorkerRole::configName)
                .collect(Collectors.joining(", "));
    }

    private static String trimmed(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        return t.isEmpty() ? null : t;
    }
}
