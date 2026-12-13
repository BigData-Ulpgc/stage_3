package es.ulpgc.bigdata.worker;

import java.util.Objects;

/**
 * A role that works in its own threads (ingest, index, coordinator): started once the HTTP
 * server runs, stopped before it.
 */
public interface BackgroundRole extends AutoCloseable {

    void start();

    @Override
    void close();

    static BackgroundRole of(Runnable start, Runnable close) {
        Objects.requireNonNull(start, "start");
        Objects.requireNonNull(close, "close");
        return new BackgroundRole() {
            @Override
            public void start() {
                start.run();
            }

            @Override
            public void close() {
                close.run();
            }
        };
    }
}
