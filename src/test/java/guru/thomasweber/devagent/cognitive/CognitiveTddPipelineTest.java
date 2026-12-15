package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
import guru.thomasweber.devagent.model.GateVerdict;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.testutil.GateVerdictMother;
import guru.thomasweber.devagent.testutil.ImplementationPlanMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.PreCommitGateService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.UiEventPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CognitiveTddPipelineTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given clean first-pass TDD and gatekeeper approval - when CognitiveTddPipeline runs - then captures firstCandidateSha with 0 internal turns")
    void givenCleanFirstPass_whenExecuted_thenZeroInternalReviewTurns() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-100"));
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        FullStackCodeSynthesizerAiService coder = mock(FullStackCodeSynthesizerAiService.class);
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        PreCommitGateService preCommitGate = mock(PreCommitGateService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());

        ImplementationPlan plan = ImplementationPlanMother.simple();
        when(contextLoader.load(eq(tempDir), eq(worktreeDir), anyString(), any()))
            .thenReturn(CognitiveContextLoader.CognitiveContext.builder()
                .rulesContext("Use AssertJ")
                .adrs(List.of())
                .formattedAdrs("No matching ADRs.")
                .frameworkGuidance("")
                .build());
        when(planner.draftPlan(anyString(), anyString(), anyString(), anyString())).thenReturn(plan);
        when(coder.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn("Implemented step");
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, null, "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(worktreeDir, null, "*Test", "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(gitService.computeDiffAgainstBase(worktreeDir, "base-sha")).thenReturn("+ class Health {}");
        when(preCommitGate.evaluate(eq("TASK-100"), eq(worktreeDir), anyString(), any(), eq(false)))
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(true).summary("ok").build());
        when(gitService.createCandidateSnapshot(worktreeDir)).thenReturn("candidate-sha-1");
        when(gatekeeper.evaluate(anyString(), any(List.class))).thenReturn(GateVerdictMother.approved());

        CognitiveTddPipeline pipeline = new CognitiveTddPipeline(
            planner,
            coder,
            gatekeeper,
            preCommitGate,
            buildService,
            gitService,
            breaker,
            contextLoader,
            uiPublisher
        );

        WorktreeState state = WorktreeStateMother.builder("TASK-100").build();
        DevAgentConfig config = configLoader.loadFromYaml("");
        CognitiveExecutionResult result = pipeline.execute(
            CognitiveTddPipeline.PipelineRequest.builder()
                .repoRoot(tempDir)
                .worktreePath(worktreeDir)
                .state(state)
                .instruction("Add health check")
                .baseCommit("base-sha")
                .targetDir("target-agent")
                .autoApprove(true)
                .offline(false)
                .config(config)
                .build()
        );

        assertThat(result.succeeded()).isTrue();
        assertThat(result.firstCandidateSha()).isEqualTo("candidate-sha-1");
        assertThat(result.internalReviewTurns()).isZero();
        assertThat(result.approvedPlanJson()).contains("Implement health check endpoint");
        verify(breaker, times(3)).recordSuccess("TASK-100");
    }

    @Test
    @DisplayName("Given ArchitectGatekeeper rejection followed by approval - when CognitiveTddPipeline runs - then records ARCHITECT_GATE turn and fixes diff")
    void givenGatekeeperRejectionThenApproval_whenExecuted_thenRecordsInternalTurn() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-101"));
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        FullStackCodeSynthesizerAiService coder = mock(FullStackCodeSynthesizerAiService.class);
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        PreCommitGateService preCommitGate = mock(PreCommitGateService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());

        when(contextLoader.load(eq(tempDir), eq(worktreeDir), anyString(), any()))
            .thenReturn(CognitiveContextLoader.CognitiveContext.builder()
                .rulesContext("")
                .adrs(List.of())
                .formattedAdrs("")
                .frameworkGuidance("")
                .build());
        when(planner.draftPlan(anyString(), anyString(), anyString(), anyString()))
            .thenReturn(ImplementationPlanMother.simple().toBuilder().phases(List.of("1. Implement")).build());
        when(coder.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn("Implemented");
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, null, "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(worktreeDir, null, "*Test", "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(gitService.computeDiffAgainstBase(worktreeDir, "base-sha")).thenReturn("+ class Health {}");
        when(preCommitGate.evaluate(eq("TASK-101"), eq(worktreeDir), anyString(), any(), eq(false)))
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(true).summary("ok").build());
        when(gitService.createCandidateSnapshot(worktreeDir)).thenReturn("candidate-sha-init");
        when(breaker.recordFailure(eq("TASK-101"), anyString(), eq(worktreeDir))).thenReturn(LoopAction.CONTINUE);

        GateVerdict rejected = GateVerdictMother.rejected("Missing @Blocking", List.of("Missing @Blocking"), List.of("Add @Blocking"));
        when(gatekeeper.evaluate(anyString(), any(List.class)))
            .thenReturn(rejected)
            .thenReturn(GateVerdictMother.approved());

        CognitiveTddPipeline pipeline = new CognitiveTddPipeline(
            planner, coder, gatekeeper, preCommitGate, buildService, gitService,
            breaker, contextLoader, uiPublisher
        );

        CognitiveExecutionResult result = pipeline.execute(
            CognitiveTddPipeline.PipelineRequest.builder()
                .repoRoot(tempDir)
                .worktreePath(worktreeDir)
                .state(WorktreeStateMother.builder("TASK-101").build())
                .instruction("Add blocking handler")
                .baseCommit("base-sha")
                .targetDir("target-agent")
                .autoApprove(true)
                .offline(false)
                .config(configLoader.loadFromYaml(""))
                .build()
        );

        assertThat(result.succeeded()).isTrue();
        assertThat(result.internalReviewTurns()).isEqualTo(1);
        assertThat(result.triggerSources()).containsExactly("ARCHITECT_GATE");
        assertThat(result.firstCandidateSha()).isEqualTo("candidate-sha-init");
        verify(gatekeeper, times(2)).evaluate(anyString(), any(List.class));
    }

    @Test
    @DisplayName("Given TDD compile/test failures, circuit breaker actions, pre-commit failure, and gatekeeper exhaustion - when executed - then handles all edge paths")
    void givenFailuresAndExhaustion_whenExecuted_thenHandlesAllBranches() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-102"));
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        FullStackCodeSynthesizerAiService coder = mock(FullStackCodeSynthesizerAiService.class);
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        PreCommitGateService preCommitGate = mock(PreCommitGateService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());

        when(contextLoader.load(eq(tempDir), eq(worktreeDir), anyString(), any()))
            .thenReturn(CognitiveContextLoader.CognitiveContext.builder()
                .rulesContext("")
                .adrs(List.of())
                .formattedAdrs("")
                .frameworkGuidance("")
                .build());
        when(planner.draftPlan(anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        when(coder.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenReturn("")
            .thenReturn("   ")
            .thenReturn("Updated");
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, null, "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(1).errorLines(List.of("syntax error")).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(worktreeDir, null, "*Test", "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(0).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(breaker.recordFailure(eq("TASK-102"), anyString(), eq(worktreeDir)))
            .thenReturn(LoopAction.INJECT_WARNING)
            .thenReturn(LoopAction.ROLLBACK_AND_PIVOT)
            .thenReturn(LoopAction.TRIP_AND_HALT);

        CognitiveTddPipeline pipeline = new CognitiveTddPipeline(
            planner, coder, gatekeeper, preCommitGate, buildService, gitService,
            breaker, contextLoader, uiPublisher
        );
        DevAgentConfig oneRetryConfig = configLoader.loadFromYaml("""
            agent:
              budget:
                max-self-healing-retries: 1
            """);
        CognitiveTddPipeline.PipelineRequest req = CognitiveTddPipeline.PipelineRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(worktreeDir)
            .state(WorktreeStateMother.builder("TASK-102").build())
            .instruction("Fail TDD")
            .baseCommit("base-sha")
            .targetDir("target-agent")
            .autoApprove(true)
            .offline(false)
            .config(oneRetryConfig)
            .build();

        // Exhaust retries in inner TDD loop (compile error -> INJECT_WARNING, test error -> ROLLBACK_AND_PIVOT)
        CognitiveExecutionResult exhaustedTdd = pipeline.execute(req);
        assertThat(exhaustedTdd.succeeded()).isFalse();
        assertThat(exhaustedTdd.summaryMessage()).contains("Inner TDD retries exhausted");

        // Pre-commit gate failure after TDD passes
        when(buildService.compile(worktreeDir, null, "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(worktreeDir, null, "*Test", "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(gitService.computeDiffAgainstBase(worktreeDir, "base-sha")).thenReturn("+ secret");
        when(preCommitGate.evaluate(eq("TASK-102"), eq(worktreeDir), anyString(), any(), eq(false)))
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(false).summary("Secret blocked").build());
        CognitiveExecutionResult preCommitBlocked = pipeline.execute(req);
        assertThat(preCommitBlocked.succeeded()).isFalse();
        assertThat(preCommitBlocked.summaryMessage()).isEqualTo("Secret blocked");

        // Gatekeeper rejection + exhaustion
        when(preCommitGate.evaluate(eq("TASK-102"), eq(worktreeDir), anyString(), any(), eq(false)))
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(true).summary("ok").build());
        when(gitService.createCandidateSnapshot(worktreeDir)).thenThrow(new IllegalStateException("no stash"));
        when(gatekeeper.evaluate(anyString(), any(List.class)))
            .thenReturn(GateVerdictMother.rejected("Bad arch", List.of("v1"), List.of("r1")));
        when(breaker.recordFailure(eq("TASK-102"), anyString(), eq(worktreeDir)))
            .thenReturn(LoopAction.CONTINUE);
        CognitiveExecutionResult gateExhausted = pipeline.execute(req);
        assertThat(gateExhausted.succeeded()).isFalse();
        assertThat(gateExhausted.summaryMessage()).contains("ArchitectGatekeeper rejected diff");

        // Gatekeeper TRIP_AND_HALT
        when(breaker.recordFailure(eq("TASK-102"), anyString(), eq(worktreeDir)))
            .thenReturn(LoopAction.TRIP_AND_HALT);
        CognitiveExecutionResult gateTripped = pipeline.execute(req);
        assertThat(gateTripped.succeeded()).isFalse();
        assertThat(gateTripped.summaryMessage()).contains("halted by circuit breaker");

        // Blank diff short-circuits gatekeeper cleanly
        when(gitService.computeDiffAgainstBase(worktreeDir, "base-sha")).thenReturn("   ");
        CognitiveExecutionResult blankDiff = pipeline.execute(req);
        assertThat(blankDiff.succeeded()).isTrue();
        assertThat(blankDiff.firstCandidateSha()).isEqualTo("base-sha");

        // Inner TDD immediate TRIP_AND_HALT
        when(buildService.compile(worktreeDir, null, "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(1).errorLines(List.of("boom")).build());
        when(breaker.recordFailure(eq("TASK-102"), anyString(), eq(worktreeDir)))
            .thenReturn(LoopAction.TRIP_AND_HALT);
        CognitiveExecutionResult innerTrip = pipeline.execute(req);
        assertThat(innerTrip.succeeded()).isFalse();
        assertThat(innerTrip.summaryMessage()).contains("Inner TDD loop halted");

        // Post-gatekeeper compile failure followed by post-gatekeeper pre-commit block
        when(buildService.compile(worktreeDir, null, "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build())
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(1).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(worktreeDir, null, "*Test", "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(gitService.computeDiffAgainstBase(worktreeDir, "base-sha")).thenReturn("+ changed");
        when(preCommitGate.evaluate(eq("TASK-102"), eq(worktreeDir), anyString(), any(), eq(false)))
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(true).summary("ok").build())
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(false).summary("Post-gate CVE").build());
        when(gatekeeper.evaluate(anyString(), any(List.class)))
            .thenReturn(GateVerdictMother.rejected("Violation", List.of("v"), List.of("fix")));
        when(breaker.recordFailure(eq("TASK-102"), anyString(), eq(worktreeDir)))
            .thenReturn(LoopAction.CONTINUE);
        CognitiveExecutionResult postGatePreCommitFail = pipeline.execute(req.toBuilder()
            .autoApprove(false)
            .config(configLoader.loadFromYaml("""
                agent:
                  budget:
                    max-self-healing-retries: 2
                """))
            .build());
        assertThat(postGatePreCommitFail.succeeded()).isFalse();
        assertThat(postGatePreCommitFail.summaryMessage()).isEqualTo("Post-gate CVE");

        // Gatekeeper returning null approves cleanly; null optional services are tolerated
        CognitiveTddPipeline minimalPipeline = new CognitiveTddPipeline(
            planner, coder, gatekeeper, null, null, null, breaker, contextLoader, null
        );
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(false);
        when(gatekeeper.evaluate(anyString(), any(List.class))).thenReturn(null);
        assertThat(minimalPipeline.execute(req).succeeded()).isTrue();

        // Null config, null worktreePath, blank baseCommit, hasErrors with exitCode=0 on compile and test
        CognitiveTddPipeline.PipelineRequest nullExtrasReq = CognitiveTddPipeline.PipelineRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(null)
            .state(WorktreeStateMother.builder("TASK-103").build())
            .instruction("Fallback branches")
            .baseCommit("  ")
            .targetDir("target-agent")
            .autoApprove(true)
            .offline(true)
            .config(null)
            .build();
        when(contextLoader.load(eq(tempDir), eq(null), anyString(), any())).thenReturn(
            CognitiveContextLoader.CognitiveContext.builder().rulesContext("").adrs(List.of()).formattedAdrs("").frameworkGuidance("").build()
        );
        when(buildService.hasApplicableBuildSystem(null)).thenReturn(false);
        when(coder.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString())).thenReturn(null);
        assertThat(minimalPipeline.execute(nullExtrasReq).succeeded()).isTrue();

        // Compile/test returning null log or errorCount > 0 with exitCode 0
        when(buildService.hasApplicableBuildSystem(worktreeDir)).thenReturn(true);
        when(buildService.compile(worktreeDir, null, "target-agent"))
            .thenReturn(null)
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(1).errorLines(List.of("warn-err")).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(worktreeDir, null, "*Test", "target-agent"))
            .thenReturn(null)
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(1).errorLines(List.of("test-err")).build());
        when(breaker.recordFailure(eq("TASK-102"), anyString(), eq(worktreeDir))).thenReturn(LoopAction.CONTINUE);
        when(gitService.computeDiffAgainstBase(worktreeDir, "base-sha")).thenReturn("");
        when(preCommitGate.evaluate(eq("TASK-102"), eq(worktreeDir), anyString(), any(), eq(false)))
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(true).summary("ok").build());
        // Run 1: compile=null, test=null -> succeeds
        assertThat(pipeline.execute(req).succeeded()).isTrue();
        // Run 2: compile hasErrors(exitCode=0) -> fail, retry compile=0 & test hasErrors(exitCode=0) -> fail (maxRetries=1) -> exhausts
        assertThat(pipeline.execute(req).succeeded()).isFalse();
    }
}
