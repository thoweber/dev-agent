package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;
import java.util.List;

/**
 * Domain representation of an engineering task execution run.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record TaskRun(
    Long id,
    String projectId,
    String taskId,
    TaskStatus status,
    String currentPhase,
    String branch,
    String baseCommit,
    String checkpointStash,
    Long pid,
    int retryCount,
    Instant createdAt,
    Instant updatedAt,
    String userStory,
    String approvedPlanJson,
    List<StepAudit> steps
) {
    public TaskRun {
        steps = List.copyOf(steps);
    }

    public static TaskRunBuilder builder() {
        return new TaskRunBuilder()
            .id(0L)
            .projectId("")
            .taskId("")
            .status(TaskStatus.PLANNING)
            .currentPhase("")
            .branch("")
            .baseCommit("")
            .checkpointStash("")
            .pid(0L)
            .createdAt(Instant.EPOCH)
            .updatedAt(Instant.EPOCH)
            .userStory("")
            .approvedPlanJson("")
            .steps(List.of());
    }
}
