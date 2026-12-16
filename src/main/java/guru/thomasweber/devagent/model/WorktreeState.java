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

    public static class WorktreeStateBuilder {
        private String taskId = "";
        private String projectId = "";
        private TaskStatus status = TaskStatus.PLANNING;
        private String phase = TaskStatus.PLANNING.name();
        private BigDecimal cost = BigDecimal.ZERO;
        private Long pid = 0L;
        private Instant pidStartedAt = Instant.EPOCH;
        private String branch = "";
        private String worktreePath = "";
        private Instant startedAt = Instant.EPOCH;
        private Instant updatedAt = Instant.EPOCH;
        private String lastMessage = "";
    }
}
