package es.ulpgc.bigdata.adapters.sourcegutenberg;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * The pause of the whole replica when Gutenberg throttles us (HTTP 429, or the 403 of its
 * anti-bot protection). Shared by every ingest thread of the worker: while it lasts, each download
 * waits before asking, so only the book that got the refusal spends an attempt, instead of every
 * book in the queue failing at once (Stage 2, review of #20).
 *
 * <p>The pause starts at 15 s and doubles at each new refusal, up to 60 s; a successful download
 * makes it short again. Several threads refused at the same moment start ONE pause. The cap keeps
 * the wait plus one download well inside the lease of a claim (120 s), because the thread waits
 * while it holds the book.
 */
final class Throttle {

    static final Duration FIRST_PAUSE = Duration.ofSeconds(15);
    static final Duration MAX_PAUSE = Duration.ofSeconds(60);

    /** How a thread waits; tests replace it. */
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final Clock clock;
    private final Sleeper sleeper;
    private Instant pausedUntil = Instant.EPOCH;
    private Duration nextPause = FIRST_PAUSE;

    Throttle(Clock clock, Sleeper sleeper) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    /** The source refused a download: pause the replica, unless it is already paused. */
    synchronized void throttled() {
        Instant now = clock.instant();
        if (now.isBefore(pausedUntil)) {
            return;
        }
        pausedUntil = now.plus(nextPause);
        Duration doubled = nextPause.multipliedBy(2);
        nextPause = doubled.compareTo(MAX_PAUSE) > 0 ? MAX_PAUSE : doubled;
    }

    /** A download went through: the next pause, if any, is short again. */
    synchronized void succeeded() {
        nextPause = FIRST_PAUSE;
    }

    /** How long the replica must still wait; zero when it may download. */
    synchronized Duration remaining() {
        Duration left = Duration.between(clock.instant(), pausedUntil);
        return left.isNegative() ? Duration.ZERO : left;
    }

    /** Waits until the pause is over; returns at once if there is none. */
    void awaitClearance() throws InterruptedException {
        Duration left = remaining();
        if (!left.isZero()) {
            sleeper.sleep(left);
        }
    }
}
