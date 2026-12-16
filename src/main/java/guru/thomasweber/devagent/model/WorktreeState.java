package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Ephemeral heartbeat state serialized atomically into {@code .git/dev-agent-worktrees/<task-id>/state.json}.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record WorktreeState(
    String taskId,
    String projectId,
    TaskStatus status,
    String phase,
    long tokens,
    BigDecimal cost,
    Long pid,
    Instant pidStartedAt,
    String branch,
    String worktreePath,
    Instant startedAt,
    Instant updatedAt,
    String lastMessage
) {
    public WorktreeState {
        TaskId.of(taskId);
    }

    public static WorktreeStateBuilder builder() {
        return new WorktreeStateBuilder()
            .taskId("")
            .projectId("")
            .status(TaskStatus.PLANNING)
            .phase(TaskStatus.PLANNING.name())
            .cost(BigDecimal.ZERO)
            .pid(0L)
            .pidStartedAt(Instant.EPOCH)
            .branch("")
            .worktreePath("")
            .startedAt(Instant.EPOCH)
            .updatedAt(Instant.EPOCH)
            .lastMessage("");
    }
}
