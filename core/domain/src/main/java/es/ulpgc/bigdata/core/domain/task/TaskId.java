package es.ulpgc.bigdata.core.domain.task;

import java.util.Objects;
import java.util.UUID;

/**
 * Identifies ONE attempt of one stage of one book: a new id on every claim. It goes into the logs
 * of every transition (plan §10) and links each cell of the node-by-task matrix to evidence
 * (statement §2.2). A retry of the same book has a different task id.
 */
public record TaskId(String value) {

    public TaskId {
        Objects.requireNonNull(value, "value");
        if (!value.matches("[A-Za-z0-9-]{1,64}")) {
            throw new IllegalArgumentException("invalid task id '" + value + "'");
        }
    }

    public static TaskId random() {
        return new TaskId(UUID.randomUUID().toString());
    }

    @Override
    public String toString() {
        return value;
    }
}
