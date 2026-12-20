package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorkerProcess;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.ProcessResultMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    @DisplayName("Given live worker worktree - when pruning orphans - then preserves directory and skips git prune")
    void testLiveWorkerPreserved() throws IOException {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        Path liveDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-LIVE"));
        WorkerProcess current = WorkerProcess.current();
        WorktreeState liveState = WorktreeStateMother.builder("TASK-LIVE")
            .status(TaskStatus.GREEN_PATCH)
            .pid(Pid.of(current.pid()))
            .pidStartedAt(current.startedAt().orElseThrow())
            .build();
        socketService.writeHeartbeat(tempDir, liveState);

        OrphanWorktreePruner pruner = new OrphanWorktreePruner(socketService, executor);

        assertThat(pruner.findOrphans(tempDir)).isEmpty();
        assertThat(pruner.pruneOrphans(tempDir)).isEmpty();
        assertThat(Files.exists(liveDir)).isTrue();
        verify(executor, never()).execute(any(), any(), any());
    }

    @ParameterizedTest
    @EnumSource(value = TaskStatus.class, names = {"COMPLETED", "FAILED", "ABORTED"})
    @DisplayName("Given terminal dead-PID worktree - when inspecting then pruning - then reports on dry-run and deletes on prune")
    void testTerminalDeadPidReportedThenPruned(TaskStatus status) throws IOException {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "worktree", "prune")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));

        Path deadDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-DEAD"));
        Files.writeString(deadDir.resolve("marker.txt"), "data");
        socketService.writeHeartbeat(
            tempDir,
            WorktreeStateMother.builder("TASK-DEAD")
                .status(status)
                .pid(Pid.of(999_999_999L))
                .build()
        );

        OrphanWorktreePruner pruner = new OrphanWorktreePruner(socketService, executor);

        assertThat(pruner.findOrphans(tempDir)).containsExactly("TASK-DEAD");
        assertThat(Files.exists(deadDir)).isTrue();
        verify(executor, never()).execute(any(), any(), any());

        assertThat(pruner.pruneOrphans(tempDir)).containsExactly("TASK-DEAD");
        assertThat(Files.exists(deadDir)).isFalse();
        verify(executor).execute(eq(List.of("git", "worktree", "prune")), eq(tempDir), any(Duration.class));
    }

    @ParameterizedTest
    @EnumSource(value = TaskStatus.class, names = {"PLANNING", "RED_TEST", "GREEN_PATCH", "VERIFYING", "QUEUED"})
    @DisplayName("Given non-terminal dead-PID worktree - when pruning orphans - then preserves worktree for dev-agent resume")
    void testNonTerminalDeadPidPreservedForResume(TaskStatus status) throws IOException {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        Path resumableDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-RESUMABLE"));
        socketService.writeHeartbeat(
            tempDir,
            WorktreeStateMother.builder("TASK-RESUMABLE")
                .status(status)
                .pid(Pid.of(999_999_999L))
                .build()
        );

        OrphanWorktreePruner pruner = new OrphanWorktreePruner(socketService, executor);

        assertThat(pruner.findOrphans(tempDir)).isEmpty();
        assertThat(pruner.pruneOrphans(tempDir)).isEmpty();
        assertThat(Files.exists(resumableDir)).isTrue();
        verify(executor, never()).execute(any(), any(), any());
    }

    @Test
    @DisplayName("Given worktree missing state.json - when pruning orphans - then preserves directory conservatively")
    void testMissingStateJsonPreservedConservatively() throws IOException {
        Path initDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-INIT"));
        Files.writeString(initDir.resolve("placeholder.txt"), "initializing");
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        OrphanWorktreePruner pruner = new OrphanWorktreePruner(JacksonTestFixture.stateSocketService(), executor);

        assertThat(pruner.findOrphans(tempDir)).isEmpty();
        assertThat(pruner.pruneOrphans(tempDir)).isEmpty();
        assertThat(Files.exists(initDir)).isTrue();
        verify(executor, never()).execute(any(), any(), any());
    }

    @Test
    @DisplayName("Given worktree with corrupt state.json - when pruning orphans - then preserves directory safely")
    void testCorruptStateJsonPreservedConservatively() throws IOException {
        Path corruptDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-CORRUPT"));
        Files.writeString(corruptDir.resolve("state.json"), "{invalid-json");
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        OrphanWorktreePruner pruner = new OrphanWorktreePruner(JacksonTestFixture.stateSocketService(), executor);

        assertThat(pruner.findOrphans(tempDir)).isEmpty();
        assertThat(pruner.pruneOrphans(tempDir)).isEmpty();
        assertThat(Files.exists(corruptDir)).isTrue();
        verify(executor, never()).execute(any(), any(), any());
    }

    @Test
    @DisplayName("Given symlink SecurityException from readState - when finding or pruning orphans - then propagates without deleting directory")
    void testSecurityExceptionPropagatesWithoutDeleting() throws IOException {
        Path dir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-SYM"));
        StateSocketService socketService = mock(StateSocketService.class);
        when(socketService.readState(tempDir, TaskId.of("TASK-SYM")))
            .thenThrow(new SecurityException("Forbidden symlink detected"));
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        OrphanWorktreePruner pruner = new OrphanWorktreePruner(socketService, executor);

        assertThatThrownBy(() -> pruner.findOrphans(tempDir))
            .isInstanceOf(SecurityException.class)
            .hasMessageContaining("symlink");
        assertThatThrownBy(() -> pruner.pruneOrphans(tempDir))
            .isInstanceOf(SecurityException.class)
            .hasMessageContaining("symlink");
        assertThat(Files.exists(dir)).isTrue();
        verify(executor, never()).execute(any(), any(), any());
    }

    @Test
    @DisplayName("Given symlink, invalid name, and regular file entries - when pruning orphans - then skips all safely")
    void testSymlinkInvalidNameAndFileSkipped() throws IOException {
        Path worktreesRoot = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees"));
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        Files.createSymbolicLink(worktreesRoot.resolve("TASK-LINK"), outside);
        Path invalidDir = Files.createDirectories(worktreesRoot.resolve("..invalid"));
        Path strayFile = Files.writeString(worktreesRoot.resolve("not-a-dir.txt"), "skip");
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        OrphanWorktreePruner pruner = new OrphanWorktreePruner(JacksonTestFixture.stateSocketService(), executor);

        assertThat(pruner.pruneOrphans(tempDir)).isEmpty();
        assertThat(Files.exists(outside)).isTrue();
        assertThat(Files.exists(invalidDir)).isTrue();
        assertThat(Files.exists(strayFile)).isTrue();
        verify(executor, never()).execute(any(), any(), any());
    }

    @Test
    @DisplayName("Given unreadable non-security exception from readState - when pruning orphans - then preserves worktree safely")
    void testUnreadableStateRuntimeExceptionPreserved() throws IOException {
        Path dir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-ERR"));
        StateSocketService socketService = mock(StateSocketService.class);
        when(socketService.readState(tempDir, TaskId.of("TASK-ERR")))
            .thenThrow(new IllegalStateException("transient IO read failure"));
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        OrphanWorktreePruner pruner = new OrphanWorktreePruner(socketService, executor);

        assertThat(pruner.pruneOrphans(tempDir)).isEmpty();
        assertThat(Files.exists(dir)).isTrue();
        verify(executor, never()).execute(any(), any(), any());
    }

    @Test
    @DisplayName("Given failing git worktree prune subprocess - when pruning orphans - then throws IllegalStateException")
    void testGitWorktreePruneFailurePropagates() throws IOException {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "worktree", "prune")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "prune lock failed"));
        Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-FAIL-PRUNE"));
        socketService.writeHeartbeat(
            tempDir,
            WorktreeStateMother.builder("TASK-FAIL-PRUNE")
                .status(TaskStatus.FAILED)
                .pid(Pid.of(999_999_999L))
                .build()
        );
        OrphanWorktreePruner pruner = new OrphanWorktreePruner(socketService, executor);

        assertThatThrownBy(() -> pruner.pruneOrphans(tempDir))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("prune lock failed");
    }

    @Test
    @DisplayName("Given stale git worktree metadata with zero orphan dirs - when pruning orphans - then retries git worktree prune")
    void testStaleGitWorktreeMetadataTriggersPruneRetry() throws IOException {
        Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees"));
        Files.createDirectories(tempDir.resolve(".git/worktrees/TASK-STALE"));
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "worktree", "prune")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        OrphanWorktreePruner pruner = new OrphanWorktreePruner(JacksonTestFixture.stateSocketService(), executor);

        assertThat(pruner.pruneOrphans(tempDir)).isEmpty();
        verify(executor).execute(eq(List.of("git", "worktree", "prune")), eq(tempDir), any(Duration.class));
    }
}
