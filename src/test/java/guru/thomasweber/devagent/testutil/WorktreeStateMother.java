package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.ChatMessage;
import guru.thomasweber.devagent.model.ModelCost;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeState;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;

/**
 * Object Mother factory providing canonical fixtures for {@link WorktreeState} domain records.
 */
public final class WorktreeStateMother {

    public static final ProjectId DEFAULT_PROJECT_ID = ProjectId.fromCoordinate("test-project-socket");
    public static final long DEAD_PID = 999999999L;

    private WorktreeStateMother() {}

    public static WorktreeState.WorktreeStateBuilder builder(String taskId) {
        Instant now = Instant.now();
        return WorktreeState.builder()
            .taskId(TaskId.of(taskId))
            .projectId(DEFAULT_PROJECT_ID)
            .status(TaskStatus.PLANNING)
            .modelCost(ModelCost.ZERO)
            .branch(BranchName.of("feature/" + taskId))
            .worktreePath(Path.of(".git/dev-agent-worktrees/" + taskId))
            .startedAt(now)
            .updatedAt(now)
            .lastMessage(ChatMessage.of("Initialized"));
    }

    public static WorktreeState active(String taskId, long pid) {
        return builder(taskId)
            .status(TaskStatus.VERIFYING)
            .pid(Pid.of(pid))
            .modelCost(ModelCost.of(1200L, new BigDecimal("0.05")))
            .lastMessage(ChatMessage.of("Executing Maven verification"))
            .build();
    }

    public static WorktreeState queued(String taskId) {
        return builder(taskId)
            .status(TaskStatus.QUEUED)
            .pid(Pid.NONE)
            .lastMessage(ChatMessage.of("Waiting for available worker permit"))
            .build();
    }

    public static WorktreeState crashed(String taskId) {
        return builder(taskId)
            .status(TaskStatus.GREEN_PATCH)
            .pid(Pid.of(DEAD_PID))
            .lastMessage(ChatMessage.of("Worker terminated unexpectedly"))
            .build();
    }

    public static WorktreeState completed(String taskId) {
        return builder(taskId)
            .status(TaskStatus.COMPLETED)
            .pid(Pid.of(DEAD_PID))
            .modelCost(ModelCost.of(2500L, new BigDecimal("0.12")))
            .lastMessage(ChatMessage.of("Task completed successfully"))
            .build();
    }
}
