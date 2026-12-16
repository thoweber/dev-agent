package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Outbound workspace verification adapter encapsulating build/test execution,
 * pre-commit security/vulnerability gating, base-commit diffing, and candidate snapshots (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class WorktreeVerificationService {

    private final BackendBuildService buildService;
    private final PreCommitGateService preCommitGateService;
    private final GitWorktreeService gitWorktreeService;
    private final Event<UiEvent> uiEvents;

    @Inject
    public WorktreeVerificationService(
        BackendBuildService buildService,
        PreCommitGateService preCommitGateService,
        GitWorktreeService gitWorktreeService,
        Event<UiEvent> uiEvents
    ) {
        this.buildService = buildService;
        this.preCommitGateService = preCommitGateService;
        this.gitWorktreeService = gitWorktreeService;
        this.uiEvents = uiEvents;
    }

    public Optional<String> verifyCompileAndTest(TaskId taskId, Path worktreePath, String targetDir) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        if (isNull(buildService) || !buildService.hasApplicableBuildSystem(worktreePath)) {
            return Optional.empty();
        }
        emitInfo(taskId, "Compiling and running local tests");
        SanitizedLog compileLog = Objects.requireNonNullElseGet(
            buildService.compile(worktreePath, "", targetDir),
            () -> SanitizedLog.builder().build()
        );
        if (compileLog.exitCode() != 0 || compileLog.hasErrors()) {
            return Optional.of(formatBuildErrors("Compilation failed", compileLog));
        }
        SanitizedLog testLog = Objects.requireNonNullElseGet(
            buildService.test(worktreePath, "", "*Test", targetDir),
            () -> SanitizedLog.builder().build()
        );
        if (testLog.exitCode() != 0 || testLog.hasErrors()) {
            return Optional.of(formatBuildErrors("Tests failed", testLog));
        }
        return Optional.empty();
    }

    public Optional<String> evaluatePreCommitGate(
        TaskId taskId,
        Path worktreePath,
        String baseCommit,
        DevAgentConfig config,
        boolean offline
    ) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        if (isNull(preCommitGateService)) {
            return Optional.empty();
        }
        String diff = computeDiff(worktreePath, baseCommit);
        PreCommitGateService.PreCommitGateResult gateResult = preCommitGateService.evaluate(
            taskId.value(), worktreePath, diff, config, offline
        );
        if (!gateResult.passed()) {
            return Optional.ofNullable(gateResult.summary());
        }
        return Optional.empty();
    }

    public String computeDiff(Path worktreePath, String baseCommit) {
        Objects.requireNonNull(worktreePath, "worktreePath must not be null");
        if (isNull(gitWorktreeService)) {
            return "";
        }
        if (baseCommit.isBlank()) {
            throw new IllegalStateException("Cannot compute diff in Git worktree without a resolved baseCommit: " + worktreePath);
        }
        return Objects.requireNonNullElse(gitWorktreeService.computeDiffAgainstBase(worktreePath, baseCommit), "");
    }

    public String captureCandidateSnapshot(Path worktreePath, String baseCommit) {
        Objects.requireNonNull(worktreePath, "worktreePath must not be null");
        if (isNull(gitWorktreeService)) {
            return Objects.requireNonNullElse(baseCommit, "HEAD");
        }
        try {
            return gitWorktreeService.createCandidateSnapshot(worktreePath);
        } catch (RuntimeException _) {
            return Objects.requireNonNullElse(baseCommit, "HEAD");
        }
    }

    private void emitInfo(TaskId taskId, String message) {
        if (nonNull(uiEvents)) {
            uiEvents.fire(UiEvent.info(taskId.value(), CognitivePhase.CODER.name(), message));
        }
    }

    private static String formatBuildErrors(String prefix, SanitizedLog log) {
        if (log.errorLines().isEmpty()) {
            return prefix + " (exit code " + log.exitCode() + ")";
        }
        return prefix + ": " + String.join(" | ", log.errorLines().stream().limit(5).toList());
    }
}
