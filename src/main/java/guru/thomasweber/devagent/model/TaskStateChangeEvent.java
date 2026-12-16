package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;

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
    public static TaskStateChangeEventBuilder builder() {
        return new TaskStateChangeEventBuilder()
            .projectId("")
            .taskId("")
            .newStatus(TaskStatus.PLANNING)
            .phaseName("")
            .stepSummary("")
            .timestamp(Instant.EPOCH);
    }
}
