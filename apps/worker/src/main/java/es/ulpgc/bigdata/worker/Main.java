package es.ulpgc.bigdata.worker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Entry point of the worker: the same jar on every machine (plan §4.2).
 *
 * <p>DR-01 skeleton: it reads and validates the configuration and reports what it would mount.
 * The adapters are wired here, by role and design, as each one is finished (plan §8.2: what is
 * not ready is not connected).
 */
public final class Main {

    private static final Logger LOG = LoggerFactory.getLogger(Main.class);

    private Main() {
    }

    public static void main(String[] args) {
        WorkerConfig config;
        try {
            config = WorkerConfig.fromEnv(System.getenv(), Main::hostname);
        } catch (ConfigException e) {
            // Fail fast with the variable in the message (plan §4.5, §10)
            System.err.println("worker: invalid configuration: " + e.getMessage());
            System.exit(2);
            return;
        }
        LOG.info("worker node_id={} roles={} design={}", config.nodeId(), config.rolesAsConfig(),
                config.design());
        LOG.warn("no adapter is mounted yet (DR-01 skeleton): the worker stops");
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return null;
        }
    }
}
