package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;

/**
 * Event emitted when an execution tool or verification step begins (ADR-016).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record ToolStartedEvent(
    TaskId taskId,
    String phase,
    String toolName,
    String targetSummary,
    Instant timestamp
) implements UiEvent {
}
