package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;

/**
 * Secret-scrubbed diagnostic notice emitted across headless and interactive consumers (ADR-016).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record DiagnosticEvent(
    String taskId,
    String phase,
    DiagnosticLevel level,
    String message,
    Instant timestamp
) implements UiEvent {
}
