package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class PollingBackoffTest {

    @Test
    @DisplayName("Given normal and interrupted thread states - when sleeping - then waits safely and preserves interrupt flag")
    void givenNormalAndInterruptedThread_whenSleeping_thenPreservesInterruptFlag() {
        PollingBackoff.sleepSafely(Duration.ofMillis(1));
        PollingBackoff defaultBackoff = PollingBackoff.systemDefault();
        assertThat(defaultBackoff.now()).isNotNull();

        AtomicReference<Duration> recorded = new AtomicReference<>();
        PollingBackoff customBackoff = new PollingBackoff(
            Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC),
            recorded::set
        );
        customBackoff.sleep(Duration.ofSeconds(3));
        assertThat(customBackoff.now()).isEqualTo(Instant.parse("2026-12-03T12:00:00Z"));
        assertThat(recorded.get()).isEqualTo(Duration.ofSeconds(3));

        PollingBackoff.ofSleeper(recorded::set).sleep(Duration.ofMillis(250));
        assertThat(recorded.get()).isEqualTo(Duration.ofMillis(250));

        Thread.currentThread().interrupt();
        try {
            PollingBackoff.sleepSafely(Duration.ofSeconds(1));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }
}
