package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorkerProcess;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.ProcessResultMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrphanWorktreePrunerTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given no worktrees directory - when finding orphans - then returns empty list")
    void testNoWorktreesDir() {
        OrphanWorktreePruner pruner = new OrphanWorktreePruner(
            JacksonTestFixture.stateSocketService(), mock(SubprocessExecutor.class)
        );
        assertThat(pruner.findOrphans(tempDir)).isEmpty();
    }

    @Test
    @DisplayName("Given live, dead terminal, missing-state, and symlink entries - when pruning - then removes only dead/missing orphans and preserves live worker")
    void testPrunesOnlySafeOrphans() throws IOException {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "worktree", "prune")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));

        Path worktreesRoot = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees"));
        Path liveDir = Files.createDirectories(worktreesRoot.resolve("TASK-LIVE"));
        Path deadDir = Files.createDirectories(worktreesRoot.resolve("TASK-DEAD"));
        Path missingStateDir = Files.createDirectories(worktreesRoot.resolve("TASK-NOSTATE"));
        Files.writeString(missingStateDir.resolve("stray.txt"), "data");
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        Files.createSymbolicLink(worktreesRoot.resolve("TASK-LINK"), outside);
        Files.createDirectories(worktreesRoot.resolve("..invalid"));
        Files.writeString(worktreesRoot.resolve("not-a-dir.txt"), "skip");
        Path corruptDir = Files.createDirectories(worktreesRoot.resolve("TASK-CORRUPT"));
        Files.writeString(corruptDir.resolve("state.json"), "{invalid-json");
        Path pendingNoPidDir = Files.createDirectories(worktreesRoot.resolve("TASK-QUEUED"));
        socketService.writeHeartbeat(
            tempDir,
            WorktreeStateMother.builder("TASK-QUEUED")
                .status(TaskStatus.QUEUED)
                .pid(Pid.NONE)
                .build()
        );

        WorkerProcess current = WorkerProcess.current();
        WorktreeState liveState = WorktreeStateMother.builder("TASK-LIVE")
            .status(TaskStatus.GREEN_PATCH)
            .pid(Pid.of(current.pid()))
            .pidStartedAt(current.startedAt().orElseThrow())
            .build();
        socketService.writeHeartbeat(tempDir, liveState);

        WorktreeState deadState = WorktreeStateMother.builder("TASK-DEAD")
            .status(TaskStatus.COMPLETED)
            .pid(Pid.of(999_999_999L))
            .build();
        socketService.writeHeartbeat(tempDir, deadState);

        OrphanWorktreePruner pruner = new OrphanWorktreePruner(socketService, executor);

        List<String> dryRun = pruner.findOrphans(tempDir);
        assertThat(dryRun).containsExactlyInAnyOrder("TASK-DEAD", "TASK-NOSTATE", "TASK-CORRUPT");
        assertThat(Files.exists(deadDir)).isTrue();
        assertThat(Files.exists(pendingNoPidDir)).isTrue();
        verify(executor, never()).execute(any(), any(), any());

        List<String> pruned = pruner.pruneOrphans(tempDir);
        assertThat(pruned).containsExactlyInAnyOrder("TASK-DEAD", "TASK-NOSTATE", "TASK-CORRUPT");
        assertThat(Files.exists(liveDir)).isTrue();
        assertThat(Files.exists(pendingNoPidDir)).isTrue();
        assertThat(Files.exists(deadDir)).isFalse();
        assertThat(Files.exists(missingStateDir)).isFalse();
        assertThat(Files.exists(corruptDir)).isFalse();
        assertThat(Files.exists(outside)).isTrue();
        verify(executor).execute(eq(List.of("git", "worktree", "prune")), eq(tempDir), any(Duration.class));
    }
}
