package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Domain representation of an engineering task execution run.
 */
@RegisterForReflection
@Getter
@Accessors(fluent = true)
@EqualsAndHashCode
@ToString
@Builder(toBuilder = true)
public final class TaskRun {

    private final Long id;
    private final ProjectId projectId;
    private final TaskId taskId;
    private final TaskStatus status;
    private final String currentPhase;
    private final BranchName branch;
    private final @Nullable CommitSha baseCommit;
    private final String checkpointStash;
    private final Pid pid;
    private final int retryCount;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final String userStory;
    private final String approvedPlanJson;
    private final List<StepAudit> steps;

    @SuppressWarnings({"java:S107", "java:S1144"})
    private TaskRun(
        Long id,
        ProjectId projectId,
        TaskId taskId,
        TaskStatus status,
        String currentPhase,
        BranchName branch,
        @Nullable CommitSha baseCommit,
        String checkpointStash,
        Pid pid,
        int retryCount,
        Instant createdAt,
        Instant updatedAt,
        String userStory,
        String approvedPlanJson,
        List<StepAudit> steps
    ) {
        this.id = id;
        this.projectId = Objects.requireNonNull(projectId, "projectId must not be null");
        this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
        this.status = status;
        this.currentPhase = currentPhase;
        this.branch = Objects.requireNonNull(branch, "branch must not be null");
        this.baseCommit = baseCommit;
        this.checkpointStash = checkpointStash;
        this.pid = pid;
        this.retryCount = retryCount;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.userStory = userStory;
        this.approvedPlanJson = approvedPlanJson;
        this.steps = List.copyOf(steps);
    }

    public Optional<CommitSha> baseCommit() {
        return Optional.ofNullable(baseCommit);
    }

    public static TaskRunBuilder builder() {
        return new TaskRunBuilder()
            .id(0L)
            .status(TaskStatus.PLANNING)
            .currentPhase("")
            .checkpointStash("")
            .pid(Pid.NONE)
            .createdAt(Instant.EPOCH)
            .updatedAt(Instant.EPOCH)
            .userStory("")
            .approvedPlanJson("")
            .steps(List.of());
    }
}
