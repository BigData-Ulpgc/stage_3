package es.ulpgc.bigdata.core.domain.cluster;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Identity of a worker in the cluster (plan §4.5). It goes into every task, lease, log line and
 * HTTP response ({@code X-Served-By}), so that the node-by-task matrix can say which machine did
 * what (statement §2.2). Letters, digits, '.', '_' and '-' only, at most 63 characters: it is
 * also used as a Consul service id and in file names.
 */
public record NodeId(String value) {

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,62}");

    public NodeId {
        Objects.requireNonNull(value, "value");
        if (!VALID.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid node id '" + value
                    + "': 1-63 characters, letters, digits, '.', '_' or '-', starting with a letter or digit");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
