package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class PollingBackoffTest {

    @Test
    @DisplayName("Given normal and interrupted thread states - when sleeping - then waits safely and preserves interrupt flag")
    void givenNormalAndInterruptedThread_whenSleeping_thenPreservesInterruptFlag() {
        PollingBackoff.sleepSafely(Duration.ofMillis(1));

        Thread.currentThread().interrupt();
        try {
            PollingBackoff.sleepSafely(Duration.ofSeconds(1));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }
}
