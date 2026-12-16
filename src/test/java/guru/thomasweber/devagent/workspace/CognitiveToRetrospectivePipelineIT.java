package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.cognitive.AdrDiscoveryService;
import guru.thomasweber.devagent.cognitive.ArchitectGatekeeper;
import guru.thomasweber.devagent.cognitive.FullStackCodeSynthesizerAiService;
import guru.thomasweber.devagent.cognitive.FullStackPlannerAiService;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.LessonRetrospectiveEntity;
import guru.thomasweber.devagent.entity.MetricLogEntity;
import guru.thomasweber.devagent.entity.RetrospectivePersistenceService;
import guru.thomasweber.devagent.entity.StepAuditEntity;
import guru.thomasweber.devagent.entity.TaskRunEntity;
import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.orchestration.FeatureLifecycleCoordinator;
import guru.thomasweber.devagent.testutil.GateVerdictMother;
import guru.thomasweber.devagent.testutil.ImplementationPlanMother;
import guru.thomasweber.devagent.testutil.PostMortemVerdictMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@QuarkusTest
class CognitiveToRetrospectivePipelineIT {

    @TempDir
    Path tempDir;

    @Inject
    FeatureLifecycleCoordinator taskExecutor;

    @Inject
    GitWorktreeService gitWorktreeService;

    @Inject
    SubprocessExecutor subprocessExecutor;

    @Inject
    DevAgentConfigLoader configLoader;

    @Inject
    ProjectIdResolver projectIdResolver;

    @Inject
    RetrospectivePersistenceService retrospectivePersistenceService;

    @Inject
    AdrDiscoveryService adrDiscoveryService;

    @Inject
    WorkspaceRulesLoader rulesLoader;

    @InjectMock
    FullStackPlannerAiService plannerAiService;

    @InjectMock
    FullStackCodeSynthesizerAiService coderAiService;

    @InjectMock
    ArchitectGatekeeper architectGatekeeper;

    @BeforeEach
    void cleanDb() {
        QuarkusTransaction.requiringNew().run(CognitiveToRetrospectivePipelineIT::deleteAll);
    }

    private static void deleteAll() {
        LessonRetrospectiveEntity.deleteAll();
        MetricLogEntity.deleteAll();
        StepAuditEntity.deleteAll();
        TaskRunEntity.deleteAll();
    }

    @Test
    @DisplayName("Given clean first-pass cognitive run in real Git worktree - when executed - then skips conductPostMortem at $0.00")
    void givenCleanFirstPassInWorktree_whenExecuted_thenSkipsPostMortemAtZeroCost() throws Exception {
        Path repoRoot = initGitRepo("repo-clean");
        WorktreeAllocation allocation = gitWorktreeService.allocateWorktree(
            repoRoot, "TASK-IT-CLEAN", "clean-feature", configLoader.loadForWorkspace(repoRoot).isolation(), "target-agent"
        );
        when(plannerAiService.draftPlan(anyString(), anyString(), anyString(), anyString()))
            .thenReturn(ImplementationPlanMother.simple().toBuilder().phases(List.of("1. Implement")).build());
        when(coderAiService.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                Files.writeString(allocation.worktreePath().resolve("Feature.txt"), "clean feature\n");
                return "Created Feature.txt";
            });
        when(architectGatekeeper.evaluate(anyString(), any(List.class)))
            .thenReturn(GateVerdictMother.approved());

        ProjectId projectIdObj = projectIdResolver.resolveForPath(repoRoot);
        String projectId = projectIdObj.idString();
        WorktreeState initial = WorktreeStateMother.builder("TASK-IT-CLEAN")
            .projectId(projectIdObj)
            .branch(BranchName.of(allocation.branch()))
            .worktreePath(allocation.worktreePath())
            .build();

        WorktreeState terminal = taskExecutor.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(repoRoot)
                .executionRoot(allocation.worktreePath())
                .initialState(initial)
                .allocation(allocation)
                .instruction("Add clean feature")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(false)
                .autoApprove(true)
                .offline(true)
                .build()
        );

        assertThat(terminal.status()).isEqualTo(TaskStatus.COMPLETED);
        verify(architectGatekeeper, never()).conductPostMortem(anyString(), anyString(), anyString());

        Optional<LessonRetrospective> retro = retrospectivePersistenceService.findByProjectAndTask(projectId, "TASK-IT-CLEAN");
        assertThat(retro).isPresent();
        assertThat(retro.get().ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);
        assertThat(retro.get().internalReviewTurns()).isZero();
        assertThat(repoRoot.resolve(".agents/lessons/TASK-IT-CLEAN.md")).doesNotExist();
    }

    @Test
    @DisplayName("Given gatekeeper rejection followed by fix in real Git worktree - when executed - then writes lesson and proposed learned rule isolated from BM25 until ACTIVE")
    void givenGatekeeperRejectionInWorktree_whenExecuted_thenWritesLessonAndIsolatedProposedRule() throws Exception {
        Path repoRoot = initGitRepo("repo-learn");
        WorktreeAllocation allocation = gitWorktreeService.allocateWorktree(
            repoRoot, "TASK-IT-LEARN", "blocking-fix", configLoader.loadForWorkspace(repoRoot).isolation(), "target-agent"
        );
        when(plannerAiService.draftPlan(anyString(), anyString(), anyString(), anyString()))
            .thenReturn(ImplementationPlanMother.simple().toBuilder().phases(List.of("1. Implement")).build());
        when(coderAiService.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                Path file = allocation.worktreePath().resolve("Handler.java");
                if (!Files.exists(file)) {
                    Files.writeString(file, "class Handler { void handle() {} }\n");
                } else {
                    Files.writeString(file, "class Handler { /* @Blocking */ void handle() {} }\n");
                }
                return "Updated Handler.java";
            });
        when(architectGatekeeper.evaluate(anyString(), any(List.class)))
            .thenReturn(GateVerdictMother.rejected("Missing @Blocking", List.of("Missing @Blocking"), List.of("Add @Blocking")))
            .thenReturn(GateVerdictMother.approved());
        when(architectGatekeeper.conductPostMortem(anyString(), anyString(), anyString()))
            .thenReturn(PostMortemVerdictMother.proposedNew());

        ProjectId projectIdObj = projectIdResolver.resolveForPath(repoRoot);
        String projectId = projectIdObj.idString();
        WorktreeState initial = WorktreeStateMother.builder("TASK-IT-LEARN")
            .projectId(projectIdObj)
            .branch(BranchName.of(allocation.branch()))
            .worktreePath(allocation.worktreePath())
            .build();

        WorktreeState terminal = taskExecutor.execute(
            WorktreeTaskExecutor.ExecutionRequest.builder()
                .repoRoot(repoRoot)
                .executionRoot(allocation.worktreePath())
                .initialState(initial)
                .allocation(allocation)
                .instruction("Add blocking handler")
                .targetDir(TargetDir.DEFAULT)
                .autoPruneOnComplete(false)
                .autoApprove(true)
                .offline(true)
                .build()
        );

        assertThat(terminal.status()).isEqualTo(TaskStatus.COMPLETED);
        verify(architectGatekeeper).conductPostMortem(anyString(), anyString(), anyString());

        Path lessonFile = repoRoot.resolve(".agents/lessons/TASK-IT-LEARN.md");
        Path ruleFile = repoRoot.resolve(".agents/rules/learned/blocking-panache-handler.md");
        assertThat(lessonFile).exists();
        assertThat(ruleFile).exists();
        assertThat(Files.readString(ruleFile)).contains("status: proposed");

        // Anti-poisoning isolation: proposed learned rule must NOT be indexed or loaded into prompts
        List<ArchitecturalRecord> discoveredWhileProposed = adrDiscoveryService.discoverRecords(repoRoot);
        assertThat(discoveredWhileProposed).isEmpty();
        assertThat(rulesLoader.loadRulesContext(repoRoot))
            .doesNotContain("Annotate blocking Panache endpoints with @Blocking");

        // Once human promotes to ACTIVE, BM25 and rules loader include it
        Files.writeString(ruleFile, Files.readString(ruleFile).replace("status: proposed", "status: ACTIVE"));
        List<ArchitecturalRecord> discoveredAfterActive = adrDiscoveryService.discoverRecords(repoRoot);
        assertThat(discoveredAfterActive)
            .extracting(ArchitecturalRecord::id)
            .contains("LEARNED-blocking-panache-handler");
        assertThat(rulesLoader.loadRulesContext(repoRoot))
            .contains("Annotate blocking Panache endpoints with @Blocking");

        Optional<LessonRetrospective> retro = retrospectivePersistenceService.findByProjectAndTask(projectId, "TASK-IT-LEARN");
        assertThat(retro).isPresent();
        assertThat(retro.get().ruleOutcome()).isEqualTo(RuleOutcome.PROPOSED_NEW);
        assertThat(retro.get().internalReviewTurns()).isEqualTo(1);
        assertThat(retro.get().firstCandidateSha()).isNotEqualTo(allocation.baseCommit());
        String isolatedDelta = gitWorktreeService.computeDiffBetween(
            allocation.worktreePath(),
            retro.get().firstCandidateSha(),
            retro.get().finalCommitSha()
        );
        assertThat(isolatedDelta)
            .contains("/* @Blocking */")
            .doesNotContain("+class Handler { void handle() {} }");

        long retroMetricsCount = QuarkusTransaction.requiringNew().call(() ->
            MetricLogEntity.count("cognitivePhase", CognitivePhase.RETROSPECTIVE)
        );
        assertThat(retroMetricsCount).isEqualTo(1L);
    }

    private Path initGitRepo(String name) throws Exception {
        Path repoRoot = Files.createDirectories(tempDir.resolve(name));
        subprocessExecutor.execute(List.of("git", "init"), repoRoot, Duration.ofSeconds(10));
        subprocessExecutor.execute(List.of("git", "config", "user.email", "it@example.com"), repoRoot, Duration.ofSeconds(10));
        subprocessExecutor.execute(List.of("git", "config", "user.name", "IT Runner"), repoRoot, Duration.ofSeconds(10));
        Files.writeString(repoRoot.resolve("README.md"), "# Test Repo\n");
        subprocessExecutor.execute(List.of("git", "add", "README.md"), repoRoot, Duration.ofSeconds(10));
        subprocessExecutor.execute(List.of("git", "commit", "-m", "initial"), repoRoot, Duration.ofSeconds(10));
        return repoRoot;
    }
}
