package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;
import java.util.Objects;

/**
 * Event published upon task lifecycle transitions to trigger state synchronization and Markdown projections.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record TaskStateChangeEvent(
    String projectId,
    String taskId,
    TaskStatus newStatus,
    String phaseName,
    String stepSummary,
    Instant timestamp
) {
    public TaskStateChangeEvent {
        phaseName = Objects.requireNonNullElse(phaseName, "");
        stepSummary = Objects.requireNonNullElse(stepSummary, "");
    }
}
