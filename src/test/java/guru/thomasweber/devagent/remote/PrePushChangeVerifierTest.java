package guru.thomasweber.devagent.remote;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import guru.thomasweber.devagent.cognitive.ArchitectGatekeeper;
import guru.thomasweber.devagent.cognitive.LlmTelemetryRecorder;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.testutil.GateVerdictMother;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.PreCommitGateService;
import guru.thomasweber.devagent.workspace.PreCommitGateService.PreCommitGateResult;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.TargetDir;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PrePushChangeVerifierTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given compile, test, and gatekeeper outcomes - when verifying changes - then enforces all gates")
    void givenBuildAndGatekeeperOutcomes_whenVerified_thenEnforcesPass() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(true);
        when(buildService.compile(tempDir, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build())
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(1).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(tempDir, "", "*Test", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build())
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(1).build());
        when(worktreeService.computeDiffAgainstBase(tempDir, "sha-1"))
            .thenReturn("--- a/A.java\n+++ b/A.java\n+ok");
        when(gatekeeper.evaluate(anyString(), anyString()))
            .thenReturn(GateVerdictMother.approved("ok"))
            .thenReturn(GateVerdictMother.rejected(List.of("ADR-001 violation")));

        PrePushChangeVerifier verifier = new PrePushChangeVerifier(
            buildService, gatekeeper, worktreeService, new SecretRedactionFilter()
        );

        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-1", "adrs")).isTrue();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-1", "adrs")).isFalse();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-1", "adrs")).isFalse();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-1", "adrs")).isFalse();
    }

    @Test
    @DisplayName("Given null/blank diff or compiler hasErrors with zero exit code - when verifying - then handles cleanly")
    void givenEdgeCases_whenVerifying_thenHandlesCleanly() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(true);
        when(buildService.compile(tempDir, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(1).errorLines(List.of("warn-err")).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(tempDir, "", "*Test", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(1).errorLines(List.of("test-err")).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(worktreeService.computeDiffAgainstBase(tempDir, "sha-1")).thenReturn("+diff");
        when(worktreeService.computeDiffAgainstBase(tempDir, "sha-blank")).thenReturn("   ");
        when(gatekeeper.evaluate("+diff", "")).thenReturn(GateVerdictMother.approved("ok"));

        PrePushChangeVerifier verifier = new PrePushChangeVerifier(
            buildService, gatekeeper, worktreeService, new SecretRedactionFilter()
        );
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-1", "")).isFalse();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-1", "")).isFalse();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-1", "")).isTrue();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-blank", "adrs")).isTrue();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "", "adrs")).isTrue();

        when(worktreeService.computeDiffAgainstBase(tempDir, "sha-protected"))
            .thenReturn("diff --git a/.github/workflows/ci.yml b/.github/workflows/ci.yml\n--- a/.github/workflows/ci.yml\n+++ b/.github/workflows/ci.yml\n+evil")
            .thenReturn("diff --git a/src/Safe.java b/.husky/pre-commit\n+evil");
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-protected", "adrs")).isFalse();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-protected", "adrs")).isFalse();

        when(worktreeService.computeDiffAgainstBase(tempDir, "sha-plus"))
            .thenReturn("--- a/.gitlab-ci.yml\n+++ b/.gitlab-ci.yml\n+evil")
            .thenReturn("--- a/src/Safe.java\n+++ b/.gitlab-ci.yml\n+evil");
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-plus", "adrs")).isFalse();
        assertThat(verifier.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-plus", "adrs")).isFalse();

        assertThat(PathGuard.isProtectedAutomationPath(null)).isFalse();
        assertThat(PathGuard.isProtectedAutomationPath("  ")).isFalse();
        assertThat(PathGuard.isProtectedAutomationPath("./mvnw")).isTrue();

        PrePushChangeVerifier minimal = new PrePushChangeVerifier(worktreeService);
        assertThat(minimal.verifyChanges(tempDir, TargetDir.DEFAULT, "sha-1", "adrs")).isTrue();
    }

    @Test
    @DisplayName("Given PreCommitGateService - when diff has secret or OSV findings - then rejects before ArchitectGatekeeper")
    void givenPreCommitGateRejection_whenVerified_thenRejectsBeforeArchitectGatekeeper() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        PreCommitGateService preCommitGateService = mock(PreCommitGateService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        DevAgentConfig config = new DevAgentConfigLoader().loadFromYaml("");

        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(false);
        when(worktreeService.computeDiffAgainstBase(tempDir, "sha-1")).thenReturn("+ token = ghp_secret");
        when(preCommitGateService.evaluate("TASK-PRE-1", tempDir, "+ token = ghp_secret", config, false))
            .thenReturn(PreCommitGateResult.builder().passed(false).summary("Secret leaked").build())
            .thenReturn(PreCommitGateResult.builder().passed(true).summary("OK").build());
        when(gatekeeper.evaluate("+ token = ghp_secret", "adrs")).thenReturn(GateVerdictMother.approved());

        PrePushChangeVerifier verifier = new PrePushChangeVerifier(
            buildService, gatekeeper, preCommitGateService, worktreeService, new SecretRedactionFilter()
        );

        PrePushChangeVerifier.VerificationRequest request = PrePushChangeVerifier.VerificationRequest.builder()
            .worktreePath(tempDir)
            .targetDir(TargetDir.DEFAULT)
            .diffBaseRef("sha-1")
            .retrievedAdrs("adrs")
            .taskId(TaskId.of("TASK-PRE-1"))
            .config(config)
            .offline(false)
            .build();

        assertThat(verifier.verifyChanges(request))
            .isFalse();
        verifyNoInteractions(gatekeeper);

        assertThat(verifier.verifyChanges(request))
            .isTrue();
        verify(gatekeeper).evaluate("+ token = ghp_secret", "adrs");
    }

    @Test
    @DisplayName("Given injected Event sink - when gatekeeper runs on cache miss - then emits GATEKEEPER CostUpdatedEvent")
    void givenEventSink_whenGatekeeperEvaluates_thenEmitsCostEvent() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(false);
        GitWorktreeService gitWorktreeService = mock(GitWorktreeService.class);
        when(gitWorktreeService.computeDiffAgainstBase(tempDir, "base-1")).thenReturn("+ safe");
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        when(gatekeeper.evaluate("+ safe", "adrs")).thenAnswer(_ -> {
            LlmTelemetryRecorder.capture(ChatResponse.builder()
                .aiMessage(AiMessage.from("{}"))
                .modelName("gemini-2.5-flash")
                .tokenUsage(new TokenUsage(300, 60))
                .build());
            return GateVerdictMother.approved();
        });
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        PrePushChangeVerifier verifier = new PrePushChangeVerifier(
            buildService,
            gatekeeper,
            mock(PreCommitGateService.class),
            gitWorktreeService,
            new SecretRedactionFilter(),
            uiEvents
        );
        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(false);
        PrePushChangeVerifier.VerificationRequest request = PrePushChangeVerifier.VerificationRequest.builder()
            .worktreePath(tempDir)
            .targetDir(TargetDir.DEFAULT)
            .diffBaseRef("base-1")
            .retrievedAdrs("adrs")
            .taskId(TaskId.of("TASK-PRE-COST"))
            .config(new DevAgentConfigLoader().loadFromYaml(""))
            .offline(false)
            .build();
        PreCommitGateService preCommit = mock(PreCommitGateService.class);
        when(preCommit.evaluate("TASK-PRE-COST", tempDir, "+ safe", request.config(), false))
            .thenReturn(PreCommitGateResult.builder().passed(true).summary("ok").build());
        PrePushChangeVerifier wiredVerifier = new PrePushChangeVerifier(
            buildService, gatekeeper, preCommit, gitWorktreeService, new SecretRedactionFilter(), uiEvents
        );

        assertThat(wiredVerifier.verifyChanges(request)).isTrue();
        assertThat(uiEvents.events())
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .singleElement()
            .satisfies(cost -> {
                assertThat(cost.taskId()).isEqualTo(TaskId.of("TASK-PRE-COST"));
                assertThat(cost.cognitivePhase()).isEqualTo(CognitivePhase.GATEKEEPER);
                assertThat(cost.promptTokens()).isEqualTo(300);
                assertThat(cost.completionTokens()).isEqualTo(60);
            });
    }
}
