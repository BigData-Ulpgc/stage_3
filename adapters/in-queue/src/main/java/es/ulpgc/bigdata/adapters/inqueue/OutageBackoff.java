package es.ulpgc.bigdata.adapters.inqueue;

import java.time.Duration;
import java.util.Objects;

/**
 * The pause of a consumer thread while a store is down (coordination contract v2, §5): the book
 * goes back to its queue at once without counting the attempt, so a thread that claimed again
 * at once would spin claim, fail, claim for as long as the outage lasts. The pause doubles on
 * each outage in a row, up to a maximum, and starts again after a turn that went through.
 *
 * <p>Not thread-safe: one per thread.
 */
final class OutageBackoff {

    static final Duration FIRST = Duration.ofSeconds(1);
    static final Duration MAX = Duration.ofSeconds(30);

    /** How the thread waits; the tests record the pauses instead. */
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final Sleeper sleeper;
    private Duration next = FIRST;

    OutageBackoff(Sleeper sleeper) {
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    /** Waits the current pause and doubles the next one. */
    Duration pause() throws InterruptedException {
        Duration pause = next;
        sleeper.sleep(pause);
        next = pause.multipliedBy(2).compareTo(MAX) > 0 ? MAX : pause.multipliedBy(2);
        return pause;
    }

    void reset() {
        next = FIRST;
    }
}
