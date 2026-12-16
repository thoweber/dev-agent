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

    public static class TaskRunBuilder {
        private Long id = 0L;
        private String projectId = "";
        private String taskId = "";
        private TaskStatus status = TaskStatus.PLANNING;
        private String currentPhase = "";
        private String branch = "";
        private String baseCommit = "";
        private String checkpointStash = "";
        private Long pid = 0L;
        private Instant createdAt = Instant.EPOCH;
        private Instant updatedAt = Instant.EPOCH;
        private String userStory = "";
        private String approvedPlanJson = "";
        private List<StepAudit> steps = List.of();
    }
}
