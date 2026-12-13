package es.ulpgc.bigdata.adapters.inqueue;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OutageBackoffTest {

    private final List<Duration> slept = new ArrayList<>();
    private final OutageBackoff backoff = new OutageBackoff(slept::add);

    @Test
    void thePauseDoublesUpToTheMaximum() throws InterruptedException {
        for (int i = 0; i < 7; i++) {
            backoff.pause();
        }

        assertEquals(List.of(1L, 2L, 4L, 8L, 16L, 30L, 30L), slept.stream().map(Duration::toSeconds).toList());
    }

    @Test
    void aTurnThatWentThroughStartsAgainFromTheFirstPause() throws InterruptedException {
        backoff.pause();
        backoff.pause();

        backoff.reset();

        assertEquals(OutageBackoff.FIRST, backoff.pause());
    }
}
