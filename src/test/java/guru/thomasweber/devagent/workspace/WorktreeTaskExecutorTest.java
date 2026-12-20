package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.TaskRunMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class WorktreeTaskExecutorTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given worktree with passing build and existing TaskRun - when executeInWorktree called - then merges metadata, notifies, and prunes worktree")
    void givenPassingBuildAndExistingRun_whenExecuted_thenMergesNotifiesAndPrunes() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-EX-1"));
        Files.writeString(worktreeDir.resolve("pom.xml"), "<project/>");
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        StateSyncService syncService = mock(StateSyncService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, "", TargetDir.of("target-custom")))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        TaskRun existing = TaskRunMother.builder("TASK-EX-1")
            .branch(BranchName.of("feature/TASK-EX-1-demo"))
            .baseCommit(null)
            .checkpointStash("")
            .userStory("Original story")
            .retryCount(3)
            .build();
        when(persistenceService.findByProjectAndTask(ProjectId.fromCoordinate("proj-1"), TaskId.of("TASK-EX-1"))).thenReturn(Optional.of(existing));
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService,
            syncService,
            buildService,
            alertService,
            persistenceService,
            worktreeService
        );
        WorktreeState initial = WorktreeStateMother.builder("TASK-EX-1")
            .projectId(ProjectId.fromCoordinate("proj-1"))
            .branch(BranchName.of("feature/TASK-EX-1-demo"))
            .build();
        WorktreeAllocation allocation = WorktreeAllocation.builder()
            .taskId(TaskId.of("TASK-EX-1"))
            .branch(BranchName.of("feature/TASK-EX-1-demo"))
            .worktreePath(worktreeDir)
            .baseCommit(CommitSha.of("commit-1"))
            .checkpointStash("stash-1")
            .hydrated(true)
            .build();

        WorktreeState result = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .allocation(allocation)
                .instruction("  ")
                .targetDir(TargetDir.of("target-custom"))
                .autoPruneOnComplete(true)
                .build()
        );

        assertThat(result.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(socketService.readState(tempDir, "TASK-EX-1"))
            .isPresent()
            .get()
            .extracting(WorktreeState::status)
            .isEqualTo(TaskStatus.COMPLETED);

        ArgumentCaptor<TaskRun> savedCaptor = ArgumentCaptor.forClass(TaskRun.class);
        verify(persistenceService).saveTask(savedCaptor.capture());
        assertThat(savedCaptor.getValue().baseCommit()).contains(CommitSha.of("commit-1"));
        assertThat(savedCaptor.getValue().checkpointStash()).isEqualTo("stash-1");
        assertThat(savedCaptor.getValue().userStory()).isEqualTo("Original story");
        assertThat(savedCaptor.getValue().retryCount()).isEqualTo(3);

        verify(syncService).projectToMarkdown(savedCaptor.getValue());
        verify(alertService).notifyTaskOutcome(tempDir, result);
        verify(worktreeService).removeWorktree(tempDir, TaskId.of("TASK-EX-1"), false, "feature/TASK-EX-1-demo");
    }

    @Test
    @DisplayName("Given failing build or exception - when executeInWorktree called - then marks FAILED, prints error, and retains worktree")
    void givenFailingBuildOrException_whenExecuted_thenMarksFailedAndRetainsWorktree() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-EX-2"));
        Files.writeString(worktreeDir.resolve("build.gradle"), "// gradle");
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        StateSyncService syncService = mock(StateSyncService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(2).build())
            .thenThrow(new IllegalStateException("compile exploded token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234"));
        when(persistenceService.findByProjectAndTask(ProjectId.fromCoordinate("proj-1"), TaskId.of("TASK-EX-2"))).thenReturn(Optional.empty());
        when(persistenceService.saveTask(any(TaskRun.class))).thenThrow(new IllegalStateException("db offline"));

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService,
            syncService,
            buildService,
            alertService,
            persistenceService,
            worktreeService
        );
        WorktreeState initial = WorktreeStateMother.builder("TASK-EX-2")
            .projectId(ProjectId.fromCoordinate("proj-1"))
            .branch(BranchName.of("feature/TASK-EX-2-fail"))
            .build();
        StringWriter errWriter = new StringWriter();
        PrintWriter err = new PrintWriter(errWriter);

        WorktreeState failedCompile = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .instruction("Build check")
                .autoPruneOnComplete(true)
                .err(err)
                .build()
        );
        assertThat(failedCompile.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(failedCompile.lastMessage().value()).contains("exit code 1");

        WorktreeState failedException = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .instruction("Build check")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(true)
                .err(err)
                .build()
        );
        assertThat(failedException.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(failedException.lastMessage().value()).contains("compile exploded");
        assertThat(errWriter.toString())
            .contains("compile exploded")
            .doesNotContain("ghp_1234567890abcdefghijklmnopqrstuvwxyz1234");
        verifyNoInteractions(worktreeService);
    }

    @Test
    @DisplayName("Given custom SPI build system without pom.xml and error-flagged log with zero exit code - fails verification cleanly")
    void givenCustomSpiBuildSystemWithErrors_whenExecuted_thenFailsVerification() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-SPI-1"));
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        StateSyncService syncService = mock(StateSyncService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(1).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService,
            syncService,
            buildService,
            alertService,
            persistenceService,
            worktreeService
        );
        WorktreeState initial = WorktreeStateMother.builder("TASK-SPI-1")
            .projectId(ProjectId.fromCoordinate("proj-spi"))
            .branch(BranchName.of("feature/TASK-SPI-1-custom"))
            .build();

        WorktreeState failedByErrors = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .instruction("Custom SPI compile")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(false)
                .build()
        );
        assertThat(failedByErrors.status()).isEqualTo(TaskStatus.FAILED);

        WorktreeState nullLogPasses = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .instruction("Custom SPI null log")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(false)
                .build()
        );
        assertThat(nullLogPasses.status()).isEqualTo(TaskStatus.COMPLETED);

        // Merge with existing baseCommit/checkpointStash + explicit instruction, and createNewRun with allocation
        TaskRun populatedExisting = TaskRunMother.builder("TASK-SPI-1")
            .baseCommit(CommitSha.of("existing-base"))
            .checkpointStash("existing-stash")
            .userStory("Old story")
            .build();
        when(persistenceService.findByProjectAndTask(ProjectId.fromCoordinate("proj-spi"), TaskId.of("TASK-SPI-1")))
            .thenReturn(Optional.of(populatedExisting))
            .thenReturn(Optional.empty());
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));

        WorktreeAllocation spiAllocation = WorktreeAllocation.builder()
            .taskId(TaskId.of("TASK-SPI-1"))
            .branch(BranchName.of("feature/TASK-SPI-1-alloc"))
            .worktreePath(worktreeDir)
            .baseCommit(CommitSha.of("alloc-base"))
            .checkpointStash("alloc-stash")
            .hydrated(true)
            .build();
        executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .allocation(spiAllocation)
                .instruction("Override story")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(false)
                .build()
        );
        executor.persistTaskRun(initial, spiAllocation, "New run story");
    }

    @Test
    @DisplayName("Given persisted baseCommit, request baseCommit, and fallback git/exception paths - when resolved - then returns expected commit or fallback")
    void givenBaseCommitAndGitFallbacks_whenResolved_thenHandlesAllPaths() {
        TaskPersistenceService persistence = mock(TaskPersistenceService.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            mock(BackendBuildService.class),
            mock(DesktopAlertService.class),
            persistence,
            gitService
        );
        WorktreeState state = WorktreeStateMother.builder("TASK-BASE").projectId(ProjectId.fromCoordinate("proj-b")).build();
        WorktreeAllocation allocWithBase = WorktreeAllocation.builder()
            .taskId(TaskId.of("TASK-BASE"))
            .branch(BranchName.of("feature/TASK-BASE"))
            .worktreePath(tempDir)
            .baseCommit(CommitSha.of("alloc-sha"))
            .build();

        // request.baseCommit takes priority, then allocation.baseCommit, then persisted TaskRun, then Git HEAD
        assertThat(executor.resolveEffectiveBaseCommit(
            WorktreeTaskExecutor.ExecutionRequest.builder().initialState(state).baseCommit(CommitSha.of("req-sha")).build(), state, tempDir
        )).contains(CommitSha.of("req-sha"));
        assertThat(executor.resolveEffectiveBaseCommit(
            WorktreeTaskExecutor.ExecutionRequest.builder().allocation(allocWithBase).build(), state, tempDir
        )).contains(CommitSha.of("alloc-sha"));

        ProjectId projB = ProjectId.fromCoordinate("proj-b");
        TaskId taskBase = TaskId.of("TASK-BASE");
        when(persistence.findByProjectAndTask(projB, taskBase))
            .thenReturn(Optional.of(TaskRunMother.builder("TASK-BASE").baseCommit(CommitSha.of("db-sha")).build()))
            .thenThrow(new IllegalStateException("db unavailable"))
            .thenReturn(Optional.empty());
        assertThat(executor.resolveEffectiveBaseCommit(
            WorktreeTaskExecutor.ExecutionRequest.builder().initialState(state).baseCommit(null).build(), state, tempDir
        )).contains(CommitSha.of("db-sha"));

        when(gitService.isGitRepository(tempDir)).thenReturn(true);
        when(gitService.resolveCurrentCommit(tempDir))
            .thenReturn("head-sha")
            .thenReturn("   ")
            .thenThrow(new IllegalStateException("git error"));
        assertThat(executor.resolveBaseCommit(projB, taskBase, tempDir)).contains(CommitSha.of("head-sha"));
        assertThat(executor.resolveBaseCommit(projB, taskBase, tempDir)).isEmpty();
        assertThat(executor.resolveCommitSafely(tempDir, "fallback-sha")).isEqualTo("fallback-sha");

        when(gitService.commitChanges(any(), any())).thenThrow(new IllegalStateException("nothing to commit"));
        executor.commitPendingLocalChangesSafely(tempDir, TaskId.of("TASK-BASE"));

        GitWorktreeService nonGitRepoService = mock(GitWorktreeService.class);
        when(nonGitRepoService.isGitRepository(tempDir)).thenReturn(false);
        when(nonGitRepoService.resolveCurrentCommit(tempDir)).thenThrow(new IllegalStateException("not git"));
        when(nonGitRepoService.commitChanges(any(), any())).thenThrow(new IllegalStateException("not git"));
        WorktreeTaskExecutor withoutGit = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            mock(BackendBuildService.class),
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            nonGitRepoService
        );
        withoutGit.commitPendingLocalChangesSafely(tempDir, TaskId.of("TASK-BASE"));
        assertThat(withoutGit.resolveCommitSafely(tempDir, "fallback-only")).isEqualTo("fallback-only");
        assertThat(withoutGit.resolveBaseCommit(projB, taskBase, tempDir)).isEmpty();
    }

    @Test
    @DisplayName("Given SecurityException and failing bookkeeping - when executeWithLifecycle unwinds - then propagates primary SecurityException with suppressed failures")
    void givenSecurityExceptionAndFailingBookkeeping_whenExecuteWithLifecycle_thenSuppressesAndRethrows() {
        StateSocketService socketService = mock(StateSocketService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        RuntimeException hbErr = new IllegalStateException("hb failed");
        RuntimeException dbErr = new IllegalStateException("db failed");
        RuntimeException alertErr = new IllegalStateException("alert failed");
        doThrow(hbErr).when(socketService).writeHeartbeat(any(), any());
        when(persistenceService.saveTask(any())).thenThrow(dbErr);
        doThrow(alertErr).when(alertService).notifyTaskOutcome(any(), any());

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService,
            mock(StateSyncService.class),
            mock(BackendBuildService.class),
            alertService,
            persistenceService,
            mock(GitWorktreeService.class)
        );
        WorktreeTaskExecutor.ExecutionRequest request = WorktreeTaskExecutor.ExecutionRequest.builder()
            .repoRoot(tempDir)
            .executionRoot(tempDir)
            .initialState(WorktreeStateMother.builder("TASK-SEC-BOOK").build())
            .instruction("sec test")
            .build();
        SecurityException primary = new SecurityException("symlink escape");

        assertThatThrownBy(() -> executor.executeWithLifecycle(request, () -> {
            throw primary;
        }))
            .isSameAs(primary)
            .satisfies(ex -> assertThat(ex.getSuppressed()).hasSize(2).contains(hbErr, alertErr));
    }
}
