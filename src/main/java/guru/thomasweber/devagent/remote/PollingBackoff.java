package guru.thomasweber.devagent.remote;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Polling clock and sleep strategy preserving thread interrupt semantics during remote
 * polling intervals (ADR-015).
 */
@RegisterForReflection
public final class PollingBackoff {

    private final Clock clock;
    private final Consumer<Duration> sleeper;

    public PollingBackoff(Clock clock, Consumer<Duration> sleeper) {
        this.clock = Objects.requireNonNullElseGet(clock, Clock::systemUTC);
        this.sleeper = Objects.requireNonNullElse(sleeper, PollingBackoff::sleepSafely);
    }

    public static PollingBackoff systemDefault() {
        return new PollingBackoff(Clock.systemUTC(), PollingBackoff::sleepSafely);
    }

    public static PollingBackoff ofSleeper(Consumer<Duration> sleeper) {
        return new PollingBackoff(Clock.systemUTC(), sleeper);
    }

    public Instant now() {
        return clock.instant();
    }

    public void sleep(Duration duration) {
        sleeper.accept(duration);
    }

    public static void sleepSafely(Duration duration) {
        try {
            Thread.sleep(Math.max(1L, duration.toMillis()));
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }
}
