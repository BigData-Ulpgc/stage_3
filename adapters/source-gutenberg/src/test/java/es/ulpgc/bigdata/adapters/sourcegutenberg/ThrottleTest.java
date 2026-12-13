package es.ulpgc.bigdata.adapters.sourcegutenberg;

import es.ulpgc.bigdata.core.application.fake.MutableClock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Stage 2's ThrottleTest, with the shorter pauses of Stage 3 and the wait. */
class ThrottleTest {

    private final MutableClock clock = new MutableClock();
    private final List<Duration> waits = new ArrayList<>();
    private final Throttle throttle = new Throttle(clock, waits::add);

    @Test
    void withoutRefusalsThereIsNoPauseAndNoWait() throws InterruptedException {
        throttle.awaitClearance();

        assertEquals(Duration.ZERO, throttle.remaining());
        assertEquals(List.of(), waits);
    }

    @Test
    void theFirstPauseIs15Seconds() {
        throttle.throttled();
        assertEquals(Duration.ofSeconds(15), throttle.remaining());

        clock.advance(Duration.ofSeconds(15));
        assertEquals(Duration.ZERO, throttle.remaining());
    }

    @Test
    void severalThreadsRefusedAtOnceStartOnePause() {
        for (int thread = 0; thread < 4; thread++) {
            throttle.throttled();
        }

        assertEquals(Duration.ofSeconds(15), throttle.remaining());
    }

    @Test
    void eachNewRefusalDoublesThePauseUpToOneMinute() {
        for (long seconds : new long[]{15, 30, 60, 60}) {
            throttle.throttled();
            assertEquals(Duration.ofSeconds(seconds), throttle.remaining());
            clock.advance(throttle.remaining());
        }
    }

    @Test
    void aSuccessfulDownloadMakesTheNextPauseShortAgain() {
        throttle.throttled();
        clock.advance(Duration.ofSeconds(15));
        throttle.throttled();
        clock.advance(Duration.ofSeconds(30));
        throttle.succeeded();

        throttle.throttled();
        assertEquals(Duration.ofSeconds(15), throttle.remaining());
    }

    @Test
    void awaitingWaitsWhatIsLeftOfThePause() throws InterruptedException {
        throttle.throttled();
        clock.advance(Duration.ofSeconds(5));

        throttle.awaitClearance();

        assertEquals(List.of(Duration.ofSeconds(10)), waits);
    }
}
