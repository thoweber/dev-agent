package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorktreeVerificationServiceTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given buildService states - when verifyCompileAndTest runs - then handles compile, test, null logs, and missing build system")
    void givenBuildServiceStates_whenVerifyCompileAndTest_thenFormatsFailuresAndPasses() {
        TaskId taskId = TaskId.of("TASK-VER-1");
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        WorktreeVerificationService nullServices = new WorktreeVerificationService(null, null, null, null);
        assertThat(nullServices.verifyCompileAndTest(taskId, tempDir, "target-agent")).isEmpty();

        BackendBuildService buildService = mock(BackendBuildService.class);
        WorktreeVerificationService service = new WorktreeVerificationService(buildService, null, null, uiEvents);

        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(false);
        assertThat(service.verifyCompileAndTest(taskId, tempDir, "target-agent")).isEmpty();

        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(true);
        when(buildService.compile(tempDir, "", "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(1).errorLines(List.of("err-1")).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(1).errorLines(List.of()).build())
            .thenReturn(null)
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(tempDir, "", "*Test", "target-agent"))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(0).errorLines(List.of("test-fail")).build())
            .thenReturn(null);

        assertThat(service.verifyCompileAndTest(taskId, tempDir, "target-agent"))
            .contains("Compilation failed: err-1");
        assertThat(service.verifyCompileAndTest(taskId, tempDir, "target-agent"))
            .contains("Compilation failed (exit code 0)");
        assertThat(service.verifyCompileAndTest(taskId, tempDir, "target-agent"))
            .contains("Tests failed: test-fail");
        assertThat(service.verifyCompileAndTest(taskId, tempDir, "target-agent")).isEmpty();
        assertThat(uiEvents.events())
            .filteredOn(DiagnosticEvent.class::isInstance)
            .map(DiagnosticEvent.class::cast)
            .hasSize(4);
    }

    @Test
    @DisplayName("Given pre-commit gate and git service - when evaluating gate, diffing, or snapshotting - then handles valid and error paths")
    void givenPreCommitAndGitService_whenEvaluatingOrDiffing_thenHandlesAllPaths() {
        TaskId taskId = TaskId.of("TASK-VER-2");
        PreCommitGateService preCommit = mock(PreCommitGateService.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        DevAgentConfig config = configLoader.loadFromYaml("");

        WorktreeVerificationService noServices = new WorktreeVerificationService(null, null, null, null);
        assertThat(noServices.evaluatePreCommitGate(taskId, tempDir, "base", config, false)).isEmpty();
        assertThat(noServices.computeDiff(tempDir, "base")).isEmpty();
        assertThat(noServices.captureCandidateSnapshot(tempDir, null)).isEqualTo("HEAD");
        assertThat(noServices.captureCandidateSnapshot(tempDir, "base-sha")).isEqualTo("base-sha");

        WorktreeVerificationService service = new WorktreeVerificationService(null, preCommit, gitService, null);
        assertThatThrownBy(() -> service.computeDiff(null, "base")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.captureCandidateSnapshot(null, "base-sha")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.computeDiff(tempDir, "")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.computeDiff(tempDir, "  ")).isInstanceOf(IllegalStateException.class);

        when(gitService.computeDiffAgainstBase(tempDir, "base-sha")).thenReturn(null).thenReturn("+ line");
        assertThat(service.computeDiff(tempDir, "base-sha")).isEmpty();

        when(preCommit.evaluate(eq("TASK-VER-2"), eq(tempDir), any(), eq(config), eq(true)))
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(false).summary("Blocked").build())
            .thenReturn(PreCommitGateService.PreCommitGateResult.builder().passed(true).summary("ok").build());
        assertThat(service.evaluatePreCommitGate(taskId, tempDir, "base-sha", config, true)).contains("Blocked");
        when(gitService.computeDiffAgainstBase(tempDir, "base-sha")).thenReturn("+ line");
        assertThat(service.evaluatePreCommitGate(taskId, tempDir, "base-sha", config, true)).isEmpty();

        when(gitService.createCandidateSnapshot(tempDir))
            .thenReturn("snap-1")
            .thenThrow(new IllegalStateException("git err"));
        assertThat(service.captureCandidateSnapshot(tempDir, "base-sha")).isEqualTo("snap-1");
        assertThat(service.captureCandidateSnapshot(tempDir, "base-sha")).isEqualTo("base-sha");
    }
}
