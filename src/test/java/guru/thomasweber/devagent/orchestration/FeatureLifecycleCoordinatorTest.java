package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.cognitive.CognitiveContextLoader;
import guru.thomasweber.devagent.cognitive.CognitiveTddPipeline;
import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.ModelCost;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.remote.RemoteDeliveryOrchestrator;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.LessonRetrospectiveMother;
import guru.thomasweber.devagent.testutil.PullRequestRefMother;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import guru.thomasweber.devagent.testutil.TaskRunMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.DesktopAlertService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.StateSocketService;
import guru.thomasweber.devagent.workspace.StateSyncService;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.workspace.WorktreeTaskExecutor;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FeatureLifecycleCoordinatorTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given promoted remote PR - when execute runs - then completes, prints summary, and prunes worktree")
    void givenPromotedPr_whenExecute_thenCompletesAndPrunes() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-REM-1"));
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        BackendBuildService buildService = mock(BackendBuildService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        when(orchestrator.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder()
            .executed(true)
            .skipped(false)
            .pullRequest(PullRequestRefMother.ready(99L))
            .deliverySucceeded(true)
            .promotedReady(true)
            .summaryMessage("PR #99 ready for review")
            .build());

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService,
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            persistenceService,
            worktreeService
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, null, orchestrator, null, new DevAgentConfigLoader()
        );
        WorktreeState initial = WorktreeStateMother.builder("TASK-REM-1").branch(BranchName.of("feature/TASK-REM-1")).build();
        StringWriter out = new StringWriter();

        WorktreeState result = coordinator.execute(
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

        assertThat(result.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(result.lastMessage().value()).contains("PR #99");
        assertThat(out.toString()).contains("PR #99 ready for review");
        verify(worktreeService).removeWorktree(tempDir, TaskId.of("TASK-REM-1"), false, "feature/TASK-REM-1");
    }

    @Test
    @DisplayName("Given failed remote delivery - when execute runs - then marks task FAILED and retains worktree")
    void givenFailedRemoteDelivery_whenExecute_thenMarksFailed() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-REM-2"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        when(orchestrator.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder()
            .executed(true)
            .skipped(false)
            .pullRequest(PullRequestRefMother.draft(100L))
            .deliverySucceeded(false)
            .promotedReady(false)
            .summaryMessage("Remote CI failed")
            .build());

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            worktreeService
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, null, orchestrator, null, new DevAgentConfigLoader()
        );
        WorktreeState result = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-REM-2").branch(BranchName.of("feature/TASK-REM-2")).build())
                .instruction("Fail remote")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(true)
                .offline(false)
                .build()
        );

        assertThat(result.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(result.lastMessage().value()).isEqualTo("Remote CI failed");
        verify(worktreeService, never()).removeWorktree(any(), any(TaskId.class), eq(false), anyString());
    }

    @Test
    @DisplayName("Given offline execution - when execute runs - then skips RemoteDeliveryOrchestrator")
    void givenOfflineMode_whenExecute_thenSkipsRemoteDelivery() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-REM-OFF"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            mock(GitWorktreeService.class)
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, null, orchestrator, null, new DevAgentConfigLoader()
        );
        WorktreeState result = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-REM-OFF").build())
                .instruction("Offline run")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(false)
                .offline(true)
                .build()
        );

        assertThat(result.status()).isEqualTo(TaskStatus.COMPLETED);
        verify(orchestrator, never()).deliver(any());
    }

    @Test
    @DisplayName("Given wired CognitiveTddPipeline, RemoteDeliveryOrchestrator, and RetrospectiveLearningCoordinator - when execute runs - then persists plan and runs retrospective")
    void givenFullPipeline_whenExecute_thenPersistsPlanAndRunsRetrospective() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-COG-1"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        RetrospectiveLearningCoordinator retrospectiveCoordinator = mock(RetrospectiveLearningCoordinator.class);

        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder()
                .succeeded(true)
                .approvedPlanJson("{\"summary\":\"Add endpoint\"}")
                .firstCandidateSha(CommitSha.of("sha-cand-1"))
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
                .initialPrSha(CommitSha.of("sha-pr-1"))
                .finalCommitSha(CommitSha.of("sha-final-2"))
                .remoteRemediationTurns(1)
                .triggerSources(List.of("REMOTE_CI"))
                .summaryMessage("PR #55 ready")
                .build()
        );
        when(persistenceService.findByProjectAndTask(ProjectId.fromCoordinate("proj-cog"), TaskId.of("TASK-COG-1")))
            .thenReturn(Optional.empty());
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> {
            TaskRun run = inv.getArgument(0);
            return run.toBuilder().id(88L).build();
        });
        when(retrospectiveCoordinator.recordAndDistill(any())).thenReturn(LessonRetrospectiveMother.proposed("TASK-COG-1"));

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            persistenceService,
            mock(GitWorktreeService.class)
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, orchestrator, retrospectiveCoordinator, new DevAgentConfigLoader()
        );

        WorktreeState result = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-COG-1").projectId(ProjectId.fromCoordinate("proj-cog")).build())
                .instruction("Add endpoint")
                .autoApprove(true)
                .offline(false)
                .build()
        );

        assertThat(result.status()).isEqualTo(TaskStatus.COMPLETED);
        ArgumentCaptor<RetrospectiveDistillationService.DistillationRequest> retroCaptor =
            ArgumentCaptor.forClass(RetrospectiveDistillationService.DistillationRequest.class);
        verify(retrospectiveCoordinator).recordAndDistill(retroCaptor.capture());
        assertThat(retroCaptor.getValue().firstCandidateSha()).contains(CommitSha.of("sha-cand-1"));
        assertThat(retroCaptor.getValue().finalCommitSha()).contains(CommitSha.of("sha-final-2"));
        assertThat(retroCaptor.getValue().internalReviewTurns()).isEqualTo(1);
        assertThat(retroCaptor.getValue().remoteRemediationTurns()).isEqualTo(1);
        assertThat(retroCaptor.getValue().triggerSources()).containsExactly("ARCHITECT_GATE", "REMOTE_CI");

        ArgumentCaptor<TaskRun> savedCaptor = ArgumentCaptor.forClass(TaskRun.class);
        verify(persistenceService, times(3)).saveTask(savedCaptor.capture());
        assertThat(savedCaptor.getAllValues().getFirst().approvedPlanJson()).contains("Add endpoint");
    }

    @Test
    @DisplayName("Given failed CognitiveTddPipeline - when execute runs - then short-circuits build and remote delivery")
    void givenFailedCognitivePipeline_whenExecute_thenShortCircuits() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-COG-FAIL"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        RetrospectiveLearningCoordinator retrospectiveCoordinator = mock(RetrospectiveLearningCoordinator.class);

        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder()
                .succeeded(false)
                .approvedPlanJson("{\"summary\":\"Rejected\"}")
                .summaryMessage("Gatekeeper rejected")
                .build()
        );

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            mock(GitWorktreeService.class)
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, orchestrator, retrospectiveCoordinator, new DevAgentConfigLoader()
        );

        WorktreeState failed = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-COG-FAIL").projectId(ProjectId.fromCoordinate("proj-cog")).build())
                .instruction("Fail cognitive")
                .autoApprove(true)
                .offline(false)
                .build()
        );

        assertThat(failed.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(failed.lastMessage().value()).isEqualTo("Gatekeeper rejected");
        verify(orchestrator, never()).deliver(any());
        verify(retrospectiveCoordinator, never()).recordAndDistill(any());
    }

    @Test
    @DisplayName("Given offline cognitive run and retrospective I/O error - when execute runs - then commits locally and completes")
    void givenOfflineCognitiveAndRetrospectiveFailure_whenExecute_thenCommitsLocallyAndCompletes() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-COG-OFF"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        RetrospectiveLearningCoordinator retrospectiveCoordinator = mock(RetrospectiveLearningCoordinator.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder()
                .succeeded(true)
                .firstCandidateSha(CommitSha.of("sha-1"))
                .internalReviewTurns(0)
                .summaryMessage("Clean")
                .build()
        );
        when(worktreeService.resolveCurrentCommit(worktreeDir)).thenReturn("sha-committed");
        TaskRun existingRun = TaskRunMother.builder("TASK-COG-OFF")
            .id(99L)
            .baseCommit(null)
            .checkpointStash("")
            .build();
        when(persistenceService.findByProjectAndTask(ProjectId.fromCoordinate("proj-cog"), TaskId.of("TASK-COG-OFF")))
            .thenReturn(Optional.of(existingRun));
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));
        when(retrospectiveCoordinator.recordAndDistill(any())).thenThrow(new IllegalStateException("retro disk full"));

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            persistenceService,
            worktreeService
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, null, retrospectiveCoordinator, new DevAgentConfigLoader()
        );

        WorktreeAllocation alloc = WorktreeAllocation.builder()
            .taskId(TaskId.of("TASK-COG-OFF"))
            .branch(BranchName.of("feature/TASK-COG-OFF"))
            .worktreePath(worktreeDir)
            .baseCommit(CommitSha.of("b1"))
            .checkpointStash("s1")
            .hydrated(true)
            .build();

        WorktreeState result = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-COG-OFF").projectId(ProjectId.fromCoordinate("proj-cog")).build())
                .allocation(alloc)
                .instruction("Offline commit and catch retro")
                .autoApprove(true)
                .offline(true)
                .build()
        );

        assertThat(result.status()).isEqualTo(TaskStatus.COMPLETED);
        verify(worktreeService).commitChanges(eq(worktreeDir), any(String.class));
        verify(persistenceService, atLeastOnce()).saveTask(argThat(run ->
            Long.valueOf(99L).equals(run.id())
                && Optional.of(CommitSha.of("b1")).equals(run.baseCommit())
                && "s1".equals(run.checkpointStash())
        ));
    }

    @Test
    @DisplayName("Given single-stage constructor - when execute called - then delegates to WorktreeTaskExecutor")
    void givenSingleStageConstructor_whenExecute_thenDelegatesDirectly() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-SIMPLE"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            mock(GitWorktreeService.class)
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(executor);
        WorktreeState result = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-SIMPLE").build())
                .instruction("Simple build")
                .autoPruneOnComplete(false)
                .build()
        );
        assertThat(result.status()).isEqualTo(TaskStatus.COMPLETED);
    }

    @Test
    @DisplayName("Given failed workspace build after cognitive stage - when execute runs - then short-circuits delivery")
    void givenFailedWorkspaceBuild_whenExecute_thenShortCircuitsDelivery() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BUILD-FAIL"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(2).build());

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            mock(GitWorktreeService.class)
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, null, orchestrator, null, new DevAgentConfigLoader()
        );
        WorktreeState result = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-BUILD-FAIL").build())
                .instruction("Fail build")
                .offline(false)
                .build()
        );
        assertThat(result.status()).isEqualTo(TaskStatus.FAILED);
        verify(orchestrator, never()).deliver(any());
    }

    @Test
    @DisplayName("Given skipped remote delivery or null summary/PR/savedRun - when execute runs - then handles retrospective gracefully")
    void givenSkippedDeliveryOrNullFields_whenExecute_thenHandlesRetrospectiveSafely() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-SKIP-DEL"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        RemoteDeliveryOrchestrator orchestrator = mock(RemoteDeliveryOrchestrator.class);
        RetrospectiveLearningCoordinator retroCoordinator = mock(RetrospectiveLearningCoordinator.class);

        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));
        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder().succeeded(true).firstCandidateSha(CommitSha.of("sha-1")).build()
        );
        when(orchestrator.deliver(any()))
            .thenReturn(RemoteDeliveryOutcome.builder().executed(false).skipped(true).summaryMessage("No remote").build())
            .thenReturn(RemoteDeliveryOutcome.builder().executed(true).skipped(false).deliverySucceeded(true).summaryMessage("").build())
            .thenReturn(RemoteDeliveryOutcome.builder().skipped(true).build());

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            persistenceService,
            worktreeService
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, orchestrator, retroCoordinator, new DevAgentConfigLoader()
        );
        WorktreeTaskExecutor.ExecutionRequest req = WorktreeTaskExecutor.ExecutionRequest.builder()
            .repoRoot(tempDir)
            .executionRoot(worktreeDir)
            .initialState(WorktreeStateMother.builder("TASK-SKIP-DEL").projectId(ProjectId.fromCoordinate("proj-skip")).build())
            .instruction("Handle optional metadata")
            .autoApprove(true)
            .offline(false)
            .build();

        assertThat(coordinator.execute(req).status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(coordinator.execute(req).status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(coordinator.execute(req).status()).isEqualTo(TaskStatus.COMPLETED);
        verify(retroCoordinator, times(3)).recordAndDistill(any());
        verify(worktreeService, times(2)).commitChanges(eq(worktreeDir), anyString());
    }

    @Test
    @DisplayName("Given injected CognitiveContextLoader - when execute runs - then passes loaded CognitiveContext and TaskId into CognitiveTddPipeline")
    void givenInjectedContextLoader_whenExecute_thenForwardsLoadedContextToPipeline() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-CTX-1"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        CognitiveContext loadedContext = CognitiveContext.builder()
            .rulesContext("Use AssertJ")
            .formattedAdrs("- [ADR-001]")
            .frameworkGuidance("Quarkus")
            .build();
        when(contextLoader.load(eq(tempDir), eq(worktreeDir), eq("Build service"), any())).thenReturn(loadedContext);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(cognitivePipeline.execute(any())).thenReturn(
            CognitiveExecutionResult.builder().succeeded(true).firstCandidateSha(CommitSha.of("sha-ctx")).build()
        );
        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            mock(GitWorktreeService.class)
        );
        RemoteDeliveryOrchestrator deliveryOrchestrator = mock(RemoteDeliveryOrchestrator.class);
        when(deliveryOrchestrator.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder().skipped(true).build());
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, contextLoader, cognitivePipeline, deliveryOrchestrator,
            null, new DevAgentConfigLoader()
        );

        WorktreeState result = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-CTX-1").build())
                .instruction("Build service")
                .autoApprove(true)
                .offline(false)
                .build()
        );

        assertThat(result.status()).isEqualTo(TaskStatus.COMPLETED);
        ArgumentCaptor<CognitiveTddPipeline.PipelineRequest> captor = ArgumentCaptor.forClass(CognitiveTddPipeline.PipelineRequest.class);
        verify(cognitivePipeline).execute(captor.capture());
        assertThat(captor.getValue().taskId().value()).isEqualTo("TASK-CTX-1");
        assertThat(captor.getValue().context()).isEqualTo(loadedContext);
        assertThat(captor.getValue().targetDir()).isEqualTo(TargetDir.DEFAULT);
        assertThat(captor.getValue().baseCommit()).isEmpty();
    }

    @Test
    @DisplayName("Given blank cognitive failure summary or blank resolved commit - when execute runs - then applies fallback messages and empty finalCommitSha")
    void givenBlankFailureSummaryAndBlankResolvedCommit_whenExecute_thenAppliesFallbacks() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BLNK-1"));
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.resolveCurrentCommit(worktreeDir)).thenReturn("   ");
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(cognitivePipeline.execute(any()))
            .thenReturn(CognitiveExecutionResult.builder().succeeded(false).summaryMessage("   ").build())
            .thenReturn(CognitiveExecutionResult.builder().succeeded(true).summaryMessage("OK").build());
        RemoteDeliveryOrchestrator deliveryOrchestrator = mock(RemoteDeliveryOrchestrator.class);
        when(deliveryOrchestrator.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder().skipped(true).build());
        RetrospectiveLearningCoordinator retroCoordinator = mock(RetrospectiveLearningCoordinator.class);
        when(retroCoordinator.recordAndDistill(any())).thenReturn(LessonRetrospectiveMother.proposed("TASK-BLNK-1"));

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            worktreeService
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, deliveryOrchestrator, retroCoordinator, new DevAgentConfigLoader()
        );

        WorktreeTaskExecutor.ExecutionRequest req = WorktreeTaskExecutor.ExecutionRequest.builder()
            .repoRoot(tempDir)
            .executionRoot(worktreeDir)
            .initialState(WorktreeStateMother.builder("TASK-BLNK-1").projectId(ProjectId.fromCoordinate("proj-blnk")).build())
            .instruction("Verify blank fallbacks")
            .autoApprove(true)
            .offline(false)
            .build();

        WorktreeState failed = coordinator.execute(req);
        assertThat(failed.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(failed.lastMessage().value()).isEqualTo("Cognitive TDD execution failed");

        WorktreeState completed = coordinator.execute(req);
        assertThat(completed.status()).isEqualTo(TaskStatus.COMPLETED);
        ArgumentCaptor<RetrospectiveDistillationService.DistillationRequest> retroCaptor =
            ArgumentCaptor.forClass(RetrospectiveDistillationService.DistillationRequest.class);
        verify(retroCoordinator).recordAndDistill(retroCaptor.capture());
        assertThat(retroCaptor.getValue().finalCommitSha()).isEmpty();
    }

    @Test
    @DisplayName("Given budget rollback policy - when cost exceeds ceiling during cognitive stage - then rolls back worktree and marks FAILED")
    void givenBudgetRollback_whenExceeded_thenRollsBackAndMarksFailed() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BUD-1"));
        TaskId taskId = TaskId.of("TASK-BUD-1");
        CommitSha baseCommit = CommitSha.of("abc1234");
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskBudgetTracker budgetTracker = new TaskBudgetTracker(events);

        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              budget:
                max-task-cost-usd: 2.00
                max-task-tokens: 250000
                on-limit-exceeded: rollback
            """);
        DevAgentConfig config = new DevAgentConfigLoader().loadForWorkspace(tempDir);

        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(worktreeService.resolveCurrentCommit(worktreeDir)).thenReturn(baseCommit.value());
        when(cognitivePipeline.execute(any())).thenAnswer(inv -> {
            budgetTracker.onUiEvent(UiEvent.cost(taskId, CognitivePhase.CODER, "coder", 50_000, 10_000, new BigDecimal("2.50"), false));
            return CognitiveExecutionResult.builder().succeeded(true).build();
        });

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            worktreeService
        );
        RemoteDeliveryOrchestrator delivery = mock(RemoteDeliveryOrchestrator.class);
        when(delivery.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder().skipped(true).build());
        RetrospectiveLearningCoordinator retro = mock(RetrospectiveLearningCoordinator.class);
        when(retro.recordAndDistill(any())).thenReturn(LessonRetrospectiveMother.proposed("TASK-BUD-1"));
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, delivery, retro, budgetTracker, new DevAgentConfigLoader()
        );
        StringWriter out = new StringWriter();

        WorktreeState outcome = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-BUD-1").build())
                .baseCommit(baseCommit)
                .instruction("Exceed budget")
                .config(config)
                .out(new PrintWriter(out))
                .build()
        );

        assertThat(outcome.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(outcome.modelCost().usd()).isEqualByComparingTo(new BigDecimal("2.50"));
        assertThat(outcome.modelCost().tokens()).isEqualTo(60_000L);
        assertThat(outcome.lastMessage().value()).contains("Budget ceiling exceeded", "rolled back");
        verify(worktreeService).resetToBase(worktreeDir, baseCommit.value(), TargetDir.DEFAULT_VALUE);
        verify(buildService, never()).compile(any(), anyString(), any());
    }

    @Test
    @DisplayName("Given budget halt policy - when tokens exceed ceiling - then retains worktree changes and marks FAILED")
    void givenBudgetHalt_whenTokensExceeded_thenRetainsWorktreeAndMarksFailed() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BUD-2"));
        TaskId taskId = TaskId.of("TASK-BUD-2");
        CommitSha baseCommit = CommitSha.of("def5678");
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        TaskBudgetTracker budgetTracker = new TaskBudgetTracker(new RecordingCdiEvent<>());

        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              budget:
                max-task-cost-usd: 10.00
                max-task-tokens: 100000
                on-limit-exceeded: halt
            """);
        DevAgentConfig config = new DevAgentConfigLoader().loadForWorkspace(tempDir);

        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(worktreeService.resolveCurrentCommit(worktreeDir)).thenReturn(baseCommit.value());
        when(cognitivePipeline.execute(any())).thenAnswer(inv -> {
            budgetTracker.onUiEvent(UiEvent.cost(taskId, CognitivePhase.PLANNING, "planner", 120_000, 0, new BigDecimal("0.30"), false));
            return CognitiveExecutionResult.builder().succeeded(true).build();
        });

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            mock(BackendBuildService.class),
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            worktreeService
        );
        RemoteDeliveryOrchestrator delivery = mock(RemoteDeliveryOrchestrator.class);
        when(delivery.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder().skipped(true).build());
        RetrospectiveLearningCoordinator retro = mock(RetrospectiveLearningCoordinator.class);
        when(retro.recordAndDistill(any())).thenReturn(LessonRetrospectiveMother.proposed("TASK-BUD-1"));
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, delivery, retro, budgetTracker, new DevAgentConfigLoader()
        );

        WorktreeState outcome = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-BUD-2").build())
                .baseCommit(baseCommit)
                .instruction("Exceed token limit")
                .config(config)
                .build()
        );

        assertThat(outcome.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(outcome.lastMessage().value()).contains("Budget ceiling exceeded", "retained");
        verify(worktreeService, never()).resetToBase(any(), anyString(), anyString());
        assertThat(outcome.modelCost().tokens()).isEqualTo(120_000L);
    }

    @Test
    @DisplayName("Given budget ceiling breached during retrospective phase - when execute runs - then propagates BudgetExceededException and marks task FAILED")
    void givenBudgetBreachDuringRetrospective_whenExceeded_thenMarksFailedWithConsumedCost() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BUD-RETRO"));
        TaskId taskId = TaskId.of("TASK-BUD-RETRO");
        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              budget:
                max-task-cost-usd: 1.00
                max-task-tokens: 250000
                on-limit-exceeded: halt
            """);
        DevAgentConfig config = new DevAgentConfigLoader().loadForWorkspace(tempDir);
        TaskBudgetTracker budgetTracker = new TaskBudgetTracker(new RecordingCdiEvent<>());
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(cognitivePipeline.execute(any())).thenReturn(CognitiveExecutionResult.builder().succeeded(true).build());
        RemoteDeliveryOrchestrator delivery = mock(RemoteDeliveryOrchestrator.class);
        when(delivery.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder().skipped(true).build());
        RetrospectiveLearningCoordinator retro = mock(RetrospectiveLearningCoordinator.class);
        when(retro.recordAndDistill(any())).thenAnswer(inv -> {
            budgetTracker.onUiEvent(UiEvent.cost(taskId, CognitivePhase.RETROSPECTIVE, "retro", 4_000, 1_000, new BigDecimal("1.50"), false));
            return LessonRetrospectiveMother.proposed("TASK-BUD-RETRO");
        });

        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            mock(GitWorktreeService.class)
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, delivery, retro, budgetTracker, new DevAgentConfigLoader()
        );

        WorktreeState outcome = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-BUD-RETRO").build())
                .instruction("Retro breach")
                .config(config)
                .build()
        );

        assertThat(outcome.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(outcome.modelCost()).isEqualTo(ModelCost.of(5_000L, new BigDecimal("1.50")));
        assertThat(outcome.lastMessage().value()).contains("Budget ceiling exceeded", "retained");
    }

    @Test
    @DisplayName("Given rollback policy and budget breach during post-push retrospective - when executed - then does not reset pushed commits and preserves COMPLETED status")
    void givenPostPushRetrospectiveBudgetBreachWithRollback_whenExecuted_thenPreservesPushedPrOutcome() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BUD-POST"));
        TaskId taskId = TaskId.of("TASK-BUD-POST");
        CommitSha baseSha = CommitSha.of("base-sha-post");
        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              budget:
                max-task-cost-usd: 1.00
                max-task-tokens: 250000
                on-limit-exceeded: rollback
            """);
        DevAgentConfig config = new DevAgentConfigLoader().loadForWorkspace(tempDir);
        TaskBudgetTracker budgetTracker = new TaskBudgetTracker(new RecordingCdiEvent<>());
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(cognitivePipeline.execute(any())).thenReturn(CognitiveExecutionResult.builder().succeeded(true).build());
        RemoteDeliveryOrchestrator delivery = mock(RemoteDeliveryOrchestrator.class);
        when(delivery.deliver(any())).thenReturn(
            RemoteDeliveryOutcome.builder()
                .executed(true)
                .skipped(false)
                .deliverySucceeded(true)
                .promotedReady(true)
                .pullRequest(PullRequestRefMother.ready(77L))
                .finalCommitSha(CommitSha.of("pushed-sha-77"))
                .summaryMessage("PR #77 ready for review")
                .build()
        );
        RetrospectiveLearningCoordinator retro = mock(RetrospectiveLearningCoordinator.class);
        when(retro.recordAndDistill(any())).thenAnswer(_ -> {
            budgetTracker.onUiEvent(UiEvent.cost(taskId, CognitivePhase.RETROSPECTIVE, "retro", 4_000, 1_000, new BigDecimal("1.50"), false));
            return LessonRetrospectiveMother.proposed("TASK-BUD-POST");
        });
        GitWorktreeService gitWorktreeService = mock(GitWorktreeService.class);
        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            gitWorktreeService
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, delivery, retro, budgetTracker, new DevAgentConfigLoader()
        );

        WorktreeState outcome = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .baseCommit(baseSha)
                .initialState(WorktreeStateMother.builder("TASK-BUD-POST").build())
                .instruction("Post-push retro breach")
                .config(config)
                .build()
        );

        assertThat(outcome.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(outcome.modelCost()).isEqualTo(ModelCost.of(5_000L, new BigDecimal("1.50")));
        assertThat(outcome.lastMessage().value()).contains("pushed PR outcome preserved");
        verify(gitWorktreeService, never()).resetToBase(eq(worktreeDir), eq(baseSha.value()), anyString());
    }

    @Test
    @DisplayName("Given rollback policy with missing base commit or failed git reset - when budget exceeded - then reports accurate status without claiming rollback")
    void givenMissingBaseOrRollbackFailure_whenBudgetExceeded_thenReportsHonestStatus() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BUD-MISS"));
        TaskId taskId = TaskId.of("TASK-BUD-MISS");
        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              budget:
                max-task-cost-usd: 0.50
                max-task-tokens: 250000
                on-limit-exceeded: rollback
            """);
        DevAgentConfig config = new DevAgentConfigLoader().loadForWorkspace(tempDir);
        TaskBudgetTracker budgetTracker = new TaskBudgetTracker(new RecordingCdiEvent<>());
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.isGitRepository(worktreeDir)).thenReturn(false);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(cognitivePipeline.execute(any())).thenAnswer(inv -> {
            budgetTracker.onUiEvent(UiEvent.cost(taskId, CognitivePhase.CODER, "coder", 5_000, 0, new BigDecimal("1.00"), false));
            return CognitiveExecutionResult.builder().succeeded(true).build();
        });
        RemoteDeliveryOrchestrator delivery = mock(RemoteDeliveryOrchestrator.class);
        RetrospectiveLearningCoordinator retro = mock(RetrospectiveLearningCoordinator.class);
        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            mock(BackendBuildService.class),
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            worktreeService
        );
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, delivery, retro, budgetTracker, new DevAgentConfigLoader()
        );

        WorktreeState missingBase = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-BUD-MISS").build())
                .instruction("No base commit")
                .config(config)
                .build()
        );
        assertThat(missingBase.lastMessage().value())
            .contains("rollback skipped: missing base commit")
            .doesNotContain("rolled back");

        when(worktreeService.resolveCurrentCommit(worktreeDir)).thenReturn("abc1234");
        doThrow(new RuntimeException("git reset failed"))
            .when(worktreeService).resetToBase(worktreeDir, "abc1234", TargetDir.DEFAULT_VALUE);
        WorktreeState failedReset = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-BUD-MISS").build())
                .baseCommit(CommitSha.of("abc1234"))
                .instruction("Reset fails")
                .config(config)
                .build()
        );
        assertThat(failedReset.lastMessage().value())
            .contains("rollback failed")
            .doesNotContain("rolled back");
    }

    @Test
    @DisplayName("Given SecurityException during budget rollback - when budget exceeded - then propagates SecurityException")
    void givenSecurityExceptionDuringRollback_whenBudgetExceeded_thenPropagates() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BUD-SEC"));
        TaskId taskId = TaskId.of("TASK-BUD-SEC");
        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              budget:
                max-task-cost-usd: 0.50
                max-task-tokens: 250000
                on-limit-exceeded: rollback
            """);
        DevAgentConfig config = new DevAgentConfigLoader().loadForWorkspace(tempDir);
        TaskBudgetTracker budgetTracker = new TaskBudgetTracker(new RecordingCdiEvent<>());
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.resolveCurrentCommit(worktreeDir)).thenReturn("abc1234");
        doThrow(new SecurityException("symlink escape"))
            .when(worktreeService).resetToBase(worktreeDir, "abc1234", TargetDir.DEFAULT_VALUE);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(cognitivePipeline.execute(any())).thenAnswer(inv -> {
            budgetTracker.onUiEvent(UiEvent.cost(taskId, CognitivePhase.CODER, "coder", 5_000, 0, new BigDecimal("1.00"), false));
            return CognitiveExecutionResult.builder().succeeded(true).build();
        });
        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            mock(BackendBuildService.class),
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            worktreeService
        );
        RemoteDeliveryOrchestrator delivery = mock(RemoteDeliveryOrchestrator.class);
        when(delivery.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder().skipped(true).build());
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, delivery, mock(RetrospectiveLearningCoordinator.class), budgetTracker, new DevAgentConfigLoader()
        );

        WorktreeTaskExecutor.ExecutionRequest request = WorktreeTaskExecutor.ExecutionRequest.builder()
            .repoRoot(tempDir)
            .executionRoot(worktreeDir)
            .initialState(WorktreeStateMother.builder("TASK-BUD-SEC").build())
            .baseCommit(CommitSha.of("abc1234"))
            .instruction("Security failure")
            .config(config)
            .build();

        assertThatThrownBy(() -> coordinator.execute(request))
            .isInstanceOf(SecurityException.class)
            .hasMessageContaining("symlink escape");
    }

    @Test
    @DisplayName("Given successful task spending below ceiling - when execute completes - then records accumulated modelCost in returned state")
    void givenBelowBudgetSuccess_whenExecuted_thenCopiesConsumedCostToOutcome() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-BUD-OK"));
        TaskId taskId = TaskId.of("TASK-BUD-OK");
        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              budget:
                max-task-cost-usd: 5.00
                max-task-tokens: 250000
                on-limit-exceeded: rollback
            """);
        DevAgentConfig config = new DevAgentConfigLoader().loadForWorkspace(tempDir);
        TaskBudgetTracker budgetTracker = new TaskBudgetTracker(new RecordingCdiEvent<>());
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        CognitiveTddPipeline cognitivePipeline = mock(CognitiveTddPipeline.class);
        when(cognitivePipeline.execute(any())).thenAnswer(_ -> {
            budgetTracker.onUiEvent(UiEvent.cost(taskId, CognitivePhase.CODER, "coder", 12_000, 3_000, new BigDecimal("0.45"), false));
            return CognitiveExecutionResult.builder().succeeded(true).build();
        });
        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            JacksonTestFixture.stateSocketService(),
            mock(StateSyncService.class),
            buildService,
            mock(DesktopAlertService.class),
            mock(TaskPersistenceService.class),
            mock(GitWorktreeService.class)
        );
        RemoteDeliveryOrchestrator delivery = mock(RemoteDeliveryOrchestrator.class);
        when(delivery.deliver(any())).thenReturn(RemoteDeliveryOutcome.builder().skipped(true).build());
        FeatureLifecycleCoordinator coordinator = new FeatureLifecycleCoordinator(
            executor, cognitivePipeline, delivery, mock(RetrospectiveLearningCoordinator.class), budgetTracker, new DevAgentConfigLoader()
        );

        WorktreeState outcome = coordinator.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(tempDir)
                .executionRoot(worktreeDir)
                .initialState(WorktreeStateMother.builder("TASK-BUD-OK").build())
                .instruction("Within budget")
                .config(config)
                .build()
        );

        assertThat(outcome.status()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(outcome.modelCost()).isEqualTo(ModelCost.of(15_000L, new BigDecimal("0.45")));
    }
}
