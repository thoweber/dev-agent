package guru.thomasweber.devagent.remote;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.time.Duration;

/**
 * Sleep helper preserving thread interrupt semantics during remote polling intervals (ADR-015).
 */
@RegisterForReflection
public final class PollingBackoff {

    private PollingBackoff() {}

    public static void sleepSafely(Duration duration) {
        try {
            Thread.sleep(Math.max(1L, duration.toMillis()));
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }
}
