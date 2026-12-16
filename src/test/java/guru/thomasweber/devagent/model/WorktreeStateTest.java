package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorktreeStateTest {

    @Test
    @DisplayName("Given WorktreeState builder without explicit cost - when built - then defaults ModelCost to zero")
    void givenDefaultCost_whenBuilt_thenDefaultsCostToZero() {
        Instant now = Instant.parse("2026-11-16T20:00:00Z");
        WorktreeState state = WorktreeState.builder()
            .taskId(TaskId.of("TASK-401"))
            .projectId(ProjectId.fromCoordinate("proj-1"))
            .status(TaskStatus.PLANNING)
            .modelCost(ModelCost.of(1500L, BigDecimal.ZERO))
            .pid(Pid.of(4242L))
            .branch(BranchName.of("feature/TASK-401-metrics"))
            .worktreePath(Path.of(".git/dev-agent-worktrees/TASK-401"))
            .startedAt(now)
            .updatedAt(now)
            .lastMessage(ChatMessage.of("Initialized worktree"))
            .build();

        assertThat(state.taskId()).isEqualTo(TaskId.of("TASK-401"));
        WorktreeState.WorktreeStateBuilder emptyBuilder = WorktreeState.builder();
        assertThatThrownBy(emptyBuilder::build).isInstanceOf(NullPointerException.class);
        assertThat(state.modelCost().usd()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(state.status()).isEqualTo(TaskStatus.PLANNING);
        assertThat(state.modelCost().tokens()).isEqualTo(1500L);
        assertThat(state.pid()).isEqualTo(Pid.of(4242L));

        WorktreeState updated = state.toBuilder()
            .status(TaskStatus.COMPLETED)
            .modelCost(ModelCost.of(1500L, new BigDecimal("0.42")))
            .build();
        assertThat(updated.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(updated.modelCost().usd()).isEqualByComparingTo("0.42");
        assertThat(updated.taskId()).isEqualTo(TaskId.of("TASK-401"));
    }
}
