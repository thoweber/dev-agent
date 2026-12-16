package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;

/**
 * Ephemeral heartbeat state serialized atomically into {@code .git/dev-agent-worktrees/<task-id>/state.json}.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record WorktreeState(
    TaskId taskId,
    ProjectId projectId,
    TaskStatus status,
    ModelCost modelCost,
    Pid pid,
    Instant pidStartedAt,
    BranchName branch,
    Path worktreePath,
    Instant startedAt,
    Instant updatedAt,
    ChatMessage lastMessage
) {
    public WorktreeState {
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(projectId, "projectId must not be null");
        Objects.requireNonNull(branch, "branch must not be null");
    }

    public static WorktreeStateBuilder builder() {
        return new WorktreeStateBuilder()
            .status(TaskStatus.PLANNING)
            .modelCost(ModelCost.ZERO)
            .pid(Pid.NONE)
            .pidStartedAt(Instant.EPOCH)
            .worktreePath(Path.of(""))
            .startedAt(Instant.EPOCH)
            .updatedAt(Instant.EPOCH)
            .lastMessage(ChatMessage.EMPTY);
    }
}
