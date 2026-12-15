package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.cognitive.CognitiveTddPipeline;
import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.remote.RemoteDeliveryOrchestrator;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.testutil.LessonRetrospectiveMother;
import guru.thomasweber.devagent.testutil.PullRequestRefMother;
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
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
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
        StateSocketService socketService = new StateSocketService();
        StateSyncService syncService = mock(StateSyncService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, null, "target-custom"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        TaskRun existing = TaskRunMother.builder("TASK-EX-1")
            .branch("feature/TASK-EX-1-demo")
            .baseCommit(null)
            .checkpointStash(null)
            .userStory("Original story")
            .retryCount(3)
            .build();
        when(persistenceService.findByProjectAndTask("proj-1", "TASK-EX-1")).thenReturn(Optional.of(existing));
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
            .projectId("proj-1")
            .branch("feature/TASK-EX-1-demo")
            .build();
        WorktreeAllocation allocation = WorktreeAllocation.builder()
            .taskId("TASK-EX-1")
            .branch("feature/TASK-EX-1-demo")
            .worktreePath(worktreeDir)
            .baseCommit("commit-1")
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
        assertThat(savedCaptor.getValue().baseCommit()).isEqualTo("commit-1");
        assertThat(savedCaptor.getValue().checkpointStash()).isEqualTo("stash-1");
        assertThat(savedCaptor.getValue().userStory()).isEqualTo("Original story");
        assertThat(savedCaptor.getValue().retryCount()).isEqualTo(3);

        verify(syncService).projectToMarkdown(savedCaptor.getValue());
        verify(alertService).notifyTaskOutcome(tempDir, result);
        verify(worktreeService).removeWorktree(tempDir, "TASK-EX-1", false, "feature/TASK-EX-1-demo");
    }

    @Test
    @DisplayName("Given failing build or exception - when executeInWorktree called - then marks FAILED, prints error, and retains worktree")
    void givenFailingBuildOrException_whenExecuted_thenMarksFailedAndRetainsWorktree() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-EX-2"));
        Files.writeString(worktreeDir.resolve("build.gradle"), "// gradle");
        StateSocketService socketService = new StateSocketService();
        StateSyncService syncService = mock(StateSyncService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, null, "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(2).build())
            .thenThrow(new IllegalStateException("compile exploded token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234"));
        when(persistenceService.findByProjectAndTask("proj-1", "TASK-EX-2")).thenReturn(Optional.empty());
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
            .projectId("proj-1")
            .branch("feature/TASK-EX-2-fail")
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
        assertThat(failedCompile.lastMessage()).contains("exit code 1");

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
        assertThat(failedException.lastMessage()).contains("compile exploded");
        assertThat(errWriter.toString())
            .contains("compile exploded")
            .doesNotContain("ghp_1234567890abcdefghijklmnopqrstuvwxyz1234");
        verifyNoInteractions(worktreeService);
    }

    @Test
    @DisplayName("Given default executor construction - when constructed - then initializes cleanly")
    void givenDefaultConstructor_whenConstructed_thenInitializes() {
        assertThat(new WorktreeTaskExecutor()).isNotNull();
    }

    @Test
    @DisplayName("Given custom SPI build system without pom.xml and error-flagged log with zero exit code - fails verification cleanly")
    void givenCustomSpiBuildSystemWithErrors_whenExecuted_thenFailsVerification() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-SPI-1"));
        StateSocketService socketService = new StateSocketService();
        StateSyncService syncService = mock(StateSyncService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, null, TargetDir.DEFAULT_VALUE))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(1).build())
            .thenReturn(null);

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService,
            syncService,
            buildService,
            alertService,
            persistenceService,
            worktreeService
        );
        WorktreeState initial = WorktreeStateMother.builder("TASK-SPI-1")
            .projectId("proj-spi")
            .branch("feature/TASK-SPI-1-custom")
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
            .baseCommit("existing-base")
            .checkpointStash("existing-stash")
            .userStory("Old story")
            .build();
        when(persistenceService.findByProjectAndTask("proj-spi", "TASK-SPI-1"))
            .thenReturn(Optional.of(populatedExisting))
            .thenReturn(Optional.empty());
        when(persistenceService.saveTask(any(TaskRun.class))).thenReturn(null);

        WorktreeAllocation spiAllocation = WorktreeAllocation.builder()
            .taskId("TASK-SPI-1")
            .branch("feature/TASK-SPI-1-alloc")
            .worktreePath(worktreeDir)
            .baseCommit("alloc-base")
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
    @DisplayName("Given RemoteDeliveryOrchestrator - when executeInWorktree runs online vs failed vs offline - then reflects remote delivery outcome")
    void givenRemoteOrchestrator_whenExecuteInWorktree_thenReflectsOutcome() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-REM-1"));
        StateSocketService socketService = new StateSocketService();
        StateSyncService syncService = mock(StateSyncService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));
        when(orchestrator.deliver(any()))
            .thenReturn(RemoteDeliveryOutcome.builder()
                .executed(true)
                .skipped(false)
                .pullRequest(PullRequestRefMother.ready(99L))
                .deliverySucceeded(true)
                .promotedReady(true)
                .summaryMessage("PR #99 ready for review")
                .build())
            .thenReturn(RemoteDeliveryOutcome.builder()
                .executed(true)
                .skipped(false)
                .pullRequest(PullRequestRefMother.ready(101L))
                .deliverySucceeded(true)
                .promotedReady(false)
                .summaryMessage("Non-draft PR #101 green")
                .build())
            .thenReturn(RemoteDeliveryOutcome.builder()
                .executed(true)
                .skipped(false)
                .pullRequest(PullRequestRefMother.draft(100L))
                .deliverySucceeded(false)
                .promotedReady(false)
                .summaryMessage("Remote CI failed")
                .build());

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService, syncService, buildService, alertService, persistenceService, worktreeService, orchestrator
        );
        WorktreeState initial = WorktreeStateMother.builder("TASK-REM-1").branch("feature/TASK-REM-1").build();
        StringWriter out = new StringWriter();

        WorktreeState promoted = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .instruction("Ship feature")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(true)
                .offline(false)
                .out(new PrintWriter(out))
                .build()
        );
        assertThat(promoted.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(promoted.lastMessage()).contains("PR #99");
        assertThat(out.toString()).contains("PR #99 ready for review");
        verify(worktreeService).removeWorktree(tempDir, "TASK-REM-1", false, "feature/TASK-REM-1");

        WorktreeState nonDraftSuccess = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .instruction("Ship non-draft PR")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(false)
                .offline(false)
                .build()
        );
        assertThat(nonDraftSuccess.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(nonDraftSuccess.lastMessage()).contains("PR #101 green");

        WorktreeState failedRemote = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .instruction("Fail remote")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(true)
                .offline(false)
                .build()
        );
        assertThat(failedRemote.status()).isEqualTo(TaskStatus.FAILED);

        WorktreeState offlineResult = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .instruction("Offline run")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(false)
                .offline(true)
                .build()
        );
        assertThat(offlineResult.status()).isEqualTo(TaskStatus.COMPLETED);
        verify(orchestrator, times(3)).deliver(any());

        // Null outcome or skipped outcome + null allocation
        when(orchestrator.deliver(any()))
            .thenReturn(null)
            .thenReturn(RemoteDeliveryOutcome.builder().executed(false).skipped(true).deliverySucceeded(true).skipReason("no token").build());
        WorktreeState nullOutcome = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .targetDir(TargetDir.DEFAULT)
                .offline(false)
                .build()
        );
        WorktreeState skippedOutcome = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(initial)
                .targetDir(TargetDir.DEFAULT)
                .offline(false)
                .build()
        );
        assertThat(nullOutcome.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(skippedOutcome.status()).isEqualTo(TaskStatus.COMPLETED);
    }

    @Test
    @DisplayName("Given wired CognitiveTddPipeline and RetrospectiveLearningCoordinator - when executeInWorktree runs - then persists plan and runs retrospective")
    void givenWiredCognitiveAndRetrospective_whenExecuted_thenPersistsPlanAndRunsRetrospective() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-COG-1"));
        StateSocketService socketService = new StateSocketService();
        StateSyncService syncService = mock(StateSyncService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        RetrospectiveLearningCoordinator retrospectiveCoordinator = mock(RetrospectiveLearningCoordinator.class);

        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder()
                .succeeded(true)
                .approvedPlanJson("{\"summary\":\"Add endpoint\"}")
                .firstCandidateSha("sha-cand-1")
                .internalReviewTurns(1)
                .triggerSources(List.of("ARCHITECT_GATE"))
                .remediationNotes(List.of("Added @Blocking"))
                .summaryMessage("Approved")
                .build()
        );
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        when(orchestrator.deliver(any())).thenReturn(
            RemoteDeliveryOutcome.builder()
                .executed(true)
                .skipped(false)
                .deliverySucceeded(true)
                .promotedReady(true)
                .pullRequest(PullRequestRefMother.ready(55L))
                .initialPrSha("sha-pr-1")
                .finalCommitSha("sha-final-2")
                .remoteRemediationTurns(1)
                .triggerSources(List.of("REMOTE_CI"))
                .summaryMessage("PR #55 ready")
                .build()
        );
        when(persistenceService.findByProjectAndTask("proj-cog", "TASK-COG-1")).thenReturn(Optional.empty());
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> {
            TaskRun run = inv.getArgument(0);
            return run.toBuilder().id(88L).build();
        });
        when(retrospectiveCoordinator.recordAndDistill(any())).thenReturn(LessonRetrospectiveMother.proposed("TASK-COG-1"));

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService,
            syncService,
            buildService,
            alertService,
            persistenceService,
            worktreeService,
            orchestrator,
            cognitivePipeline,
            retrospectiveCoordinator
        );

        WorktreeState state = WorktreeStateMother.builder("TASK-COG-1").projectId("proj-cog").build();
        WorktreeState result = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(state)
                .instruction("Add endpoint")
                .autoApprove(true)
                .offline(false)
                .build()
        );

        assertThat(result.status()).isEqualTo(TaskStatus.COMPLETED);
        ArgumentCaptor<RetrospectiveDistillationService.DistillationRequest> retroCaptor =
            ArgumentCaptor.forClass(RetrospectiveDistillationService.DistillationRequest.class);
        verify(retrospectiveCoordinator).recordAndDistill(retroCaptor.capture());
        assertThat(retroCaptor.getValue().firstCandidateSha()).isEqualTo("sha-cand-1");
        assertThat(retroCaptor.getValue().finalCommitSha()).isEqualTo("sha-final-2");
        assertThat(retroCaptor.getValue().internalReviewTurns()).isEqualTo(1);
        assertThat(retroCaptor.getValue().remoteRemediationTurns()).isEqualTo(1);
        assertThat(retroCaptor.getValue().triggerSources()).containsExactly("ARCHITECT_GATE", "REMOTE_CI");

        ArgumentCaptor<TaskRun> savedCaptor = ArgumentCaptor.forClass(TaskRun.class);
        verify(persistenceService, times(3)).saveTask(savedCaptor.capture());
        assertThat(savedCaptor.getAllValues().getFirst().approvedPlanJson()).contains("Add endpoint");

        // Failed cognitive pipeline short-circuits build and remote delivery
        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder()
                .succeeded(false)
                .approvedPlanJson("{\"summary\":\"Rejected\"}")
                .summaryMessage("Gatekeeper rejected")
                .build()
        );
        WorktreeState failedCognitive = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(state)
                .instruction("Fail cognitive")
                .autoApprove(true)
                .offline(true)
                .build()
        );
        assertThat(failedCognitive.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(failedCognitive.lastMessage()).isEqualTo("Gatekeeper rejected");

        // Offline local run commits changes via worktreeService & handles retrospective exception without failing task
        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder()
                .succeeded(true)
                .approvedPlanJson(null)
                .firstCandidateSha("sha-1")
                .internalReviewTurns(0)
                .summaryMessage("Clean")
                .build()
        );
        when(worktreeService.resolveCurrentCommit(worktreeDir)).thenReturn("sha-committed");
        when(retrospectiveCoordinator.recordAndDistill(any())).thenThrow(new IllegalStateException("retro disk full"));
        WorktreeState offlineCommitted = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(state)
                .instruction("Offline commit and catch retro")
                .autoApprove(true)
                .offline(true)
                .build()
        );
        assertThat(offlineCommitted.status()).isEqualTo(TaskStatus.COMPLETED);
        verify(worktreeService).commitChanges(eq(worktreeDir), any(String.class));

        // Exception in resolveCurrentCommit, null worktreeService during retrospective, and mergeExistingRun with approvedPlanJson
        when(worktreeService.resolveCurrentCommit(worktreeDir)).thenThrow(new IllegalStateException("detached head"));
        when(persistenceService.findByProjectAndTask("proj-cog", "TASK-COG-1"))
            .thenReturn(Optional.of(TaskRunMother.builder("TASK-COG-1").baseCommit(null).checkpointStash(null).build()));
        WorktreeAllocation alloc = WorktreeAllocation.builder()
            .taskId("TASK-COG-1")
            .branch("feature/TASK-COG-1")
            .worktreePath(worktreeDir)
            .baseCommit("b1")
            .checkpointStash("s1")
            .hydrated(true)
            .build();
        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder()
                .succeeded(true)
                .approvedPlanJson("{\"summary\":\"Merged plan\"}")
                .firstCandidateSha("sha-cand")
                .build()
        );
        WorktreeState mergedWithPlan = executor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(state)
                .allocation(alloc)
                .autoApprove(true)
                .offline(true)
                .build()
        );
        assertThat(mergedWithPlan.status()).isEqualTo(TaskStatus.COMPLETED);

        WorktreeTaskExecutor noGitExecutor = new WorktreeTaskExecutor(
            socketService, syncService, buildService, alertService, persistenceService,
            null, orchestrator, cognitivePipeline, retrospectiveCoordinator
        );
        when(orchestrator.deliver(any())).thenReturn(
            RemoteDeliveryOutcome.builder()
                .executed(true)
                .skipped(false)
                .deliverySucceeded(true)
                .promotedReady(false)
                .pullRequest(null)
                .summaryMessage(null)
                .build()
        );
        assertThat(noGitExecutor.executeInWorktree(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(state)
                .autoApprove(true)
                .offline(false)
                .build()
        ).status()).isEqualTo(TaskStatus.COMPLETED);
    }
}
