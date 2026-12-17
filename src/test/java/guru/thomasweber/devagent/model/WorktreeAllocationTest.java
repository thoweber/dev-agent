package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorktreeAllocationTest {

    @Test
    @DisplayName("Given WorktreeAllocation builder - when built and copied via toBuilder - then exposes all allocation metadata")
    void givenAllocationBuilder_whenBuilt_thenExposesFields() {
        Path worktreePath = Path.of(".git/dev-agent-worktrees/TASK-402");
        WorktreeAllocation allocation = WorktreeAllocation.builder()
            .taskId(TaskId.of("TASK-402"))
            .branch(BranchName.of("feature/TASK-402-cache"))
            .worktreePath(worktreePath)
            .baseCommit(CommitSha.of("abc123def456"))
            .checkpointStash("stash123")
            .hydrated(true)
            .build();

        assertThat(allocation.taskId()).isEqualTo(TaskId.of("TASK-402"));
        WorktreeAllocation.WorktreeAllocationBuilder emptyBuilder = WorktreeAllocation.builder();
        assertThatThrownBy(emptyBuilder::build).isInstanceOf(NullPointerException.class);
        assertThat(WorktreeAllocation.builder()
            .taskId(TaskId.of("TASK-402"))
            .branch(BranchName.forTask(TaskId.of("TASK-402")))
            .build()
            .checkpointStash()).isEmpty();
        assertThat(allocation.branch()).isEqualTo(BranchName.of("feature/TASK-402-cache"));
        assertThat(allocation.worktreePath()).isEqualTo(worktreePath);
        assertThat(allocation.baseCommit()).contains(CommitSha.of("abc123def456"));
        assertThat(allocation.checkpointStash()).isEqualTo("stash123");
        assertThat(allocation.hydrated()).isTrue();

        WorktreeAllocation nonHydrated = allocation.toBuilder()
            .hydrated(false)
            .checkpointStash("")
            .build();
        assertThat(nonHydrated.hydrated()).isFalse();
        assertThat(nonHydrated.checkpointStash()).isEmpty();
    }
}
