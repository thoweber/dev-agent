package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.ArchitectGatekeeper;
import guru.thomasweber.devagent.cognitive.LlmTelemetryRecorder;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.GateVerdict;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.PreCommitGateService;
import guru.thomasweber.devagent.workspace.PreCommitGateService.PreCommitGateResult;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.TargetDir;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import lombok.Builder;
import org.jboss.logging.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.function.Consumer;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Verifies local worktree modifications via the active {@link BackendBuildService} SPI,
 * {@link PreCommitGateService} (ADR-018), and {@link ArchitectGatekeeper} invariant evaluation
 * before pushing remote commits (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class PrePushChangeVerifier {

    private static final Logger LOG = Logger.getLogger(PrePushChangeVerifier.class);
    private static final DevAgentConfig DEFAULT_CONFIG = new DevAgentConfigLoader().loadFromYaml("");
    private static final TaskId DEFAULT_TASK_ID = TaskId.of("REMOTE-REMEDIATION");

    private final @Nullable BackendBuildService buildService;
    private final @Nullable ArchitectGatekeeper architectGatekeeper;
    private final @Nullable PreCommitGateService preCommitGateService;
    private final GitWorktreeService gitWorktreeService;
    private final SecretRedactionFilter secretFilter;
    private final @Nullable Event<UiEvent> uiEvents;

    @Inject
    public PrePushChangeVerifier(
        BackendBuildService buildService,
        ArchitectGatekeeper architectGatekeeper,
        PreCommitGateService preCommitGateService,
        GitWorktreeService gitWorktreeService,
        SecretRedactionFilter secretFilter,
        Event<UiEvent> uiEvents
    ) {
        this.buildService = buildService;
        this.architectGatekeeper = architectGatekeeper;
        this.preCommitGateService = preCommitGateService;
        this.gitWorktreeService = gitWorktreeService;
        this.secretFilter = secretFilter;
        this.uiEvents = uiEvents;
    }

    public PrePushChangeVerifier(
        BackendBuildService buildService,
        ArchitectGatekeeper architectGatekeeper,
        PreCommitGateService preCommitGateService,
        GitWorktreeService gitWorktreeService,
        SecretRedactionFilter secretFilter
    ) {
        this.buildService = buildService;
        this.architectGatekeeper = architectGatekeeper;
        this.preCommitGateService = preCommitGateService;
        this.gitWorktreeService = gitWorktreeService;
        this.secretFilter = secretFilter;
        this.uiEvents = null;
    }

    public PrePushChangeVerifier(
        BackendBuildService buildService,
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService,
        SecretRedactionFilter secretFilter
    ) {
        this.buildService = buildService;
        this.architectGatekeeper = architectGatekeeper;
        this.preCommitGateService = null;
        this.gitWorktreeService = gitWorktreeService;
        this.secretFilter = secretFilter;
        this.uiEvents = null;
    }

    public PrePushChangeVerifier(GitWorktreeService gitWorktreeService) {
        this.buildService = null;
        this.architectGatekeeper = null;
        this.preCommitGateService = null;
        this.gitWorktreeService = gitWorktreeService;
        this.secretFilter = new SecretRedactionFilter();
        this.uiEvents = null;
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record VerificationRequest(
        Path worktreePath,
        TargetDir targetDir,
        String diffBaseRef,
        String retrievedAdrs,
        TaskId taskId,
        DevAgentConfig config,
        boolean offline
    ) {
        public static VerificationRequestBuilder builder() {
            return new VerificationRequestBuilder()
                .targetDir(TargetDir.DEFAULT)
                .diffBaseRef("")
                .retrievedAdrs("")
                .taskId(DEFAULT_TASK_ID)
                .config(DEFAULT_CONFIG)
                .offline(false);
        }
    }

    public boolean verifyChanges(
        Path worktreePath,
        TargetDir targetDir,
        String diffBaseRef,
        String retrievedAdrs
    ) {
        return verifyChanges(
            VerificationRequest.builder()
                .worktreePath(worktreePath)
                .targetDir(targetDir)
                .diffBaseRef(diffBaseRef)
                .retrievedAdrs(retrievedAdrs)
                .build()
        );
    }

    public boolean verifyChanges(VerificationRequest request) {
        if (!verifyBuildAndTests(request.worktreePath(), request.targetDir())) {
            return false;
        }
        return verifyDiffAndGates(
            request.worktreePath(),
            request.diffBaseRef(),
            request.retrievedAdrs(),
            request.taskId(),
            request.config(),
            request.offline()
        );
    }

    private boolean verifyBuildAndTests(Path worktreePath, TargetDir targetDir) {
        if (isNull(buildService) || !buildService.hasApplicableBuildSystem(worktreePath)) {
            return true;
        }
        SanitizedLog compileLog = buildService.compile(worktreePath, "", targetDir);
        if (compileLog.exitCode() != 0 || compileLog.hasErrors()) {
            LOG.warnf("Local compile verification failed before remote push (exit=%d)", compileLog.exitCode());
            return false;
        }
        SanitizedLog testLog = buildService.test(worktreePath, "", "*Test", targetDir);
        if (testLog.exitCode() != 0 || testLog.hasErrors()) {
            LOG.warnf("Local test verification failed before remote push (exit=%d)", testLog.exitCode());
            return false;
        }
        return true;
    }

    private boolean verifyDiffAndGates(
        Path worktreePath,
        String diffBaseRef,
        String retrievedAdrs,
        TaskId taskId,
        DevAgentConfig config,
        boolean offline
    ) {
        if (diffBaseRef.isBlank()) {
            return true;
        }
        String diff = gitWorktreeService.computeDiffAgainstBase(worktreePath, diffBaseRef);
        if (diff.isBlank()) {
            return true;
        }
        if (hasProtectedPathModification(diff)) {
            LOG.warn("Rejected remediation diff modifying protected CI, hook, or wrapper paths.");
            return false;
        }
        if (nonNull(preCommitGateService)) {
            PreCommitGateResult preCommitResult = preCommitGateService.evaluate(
                taskId.value(), worktreePath, diff, config, offline
            );
            if (!preCommitResult.passed()) {
                LOG.warnf(
                    "PreCommitGateService rejected remediation diff: %s",
                    secretFilter.sanitize(preCommitResult.summary()).value()
                );
                return false;
            }
        }
        if (isNull(architectGatekeeper)) {
            return true;
        }
        Consumer<UiEvent> sink = nonNull(uiEvents) ? uiEvents::fire : _ -> {};
        GateVerdict verdict = LlmTelemetryRecorder.runWithCostTelemetryOrCacheHit(
            taskId,
            CognitivePhase.GATEKEEPER,
            "gatekeeper",
            sink,
            () -> architectGatekeeper.evaluate(diff, retrievedAdrs)
        );
        if (!verdict.approved()) {
            LOG.warnf("ArchitectGatekeeper rejected remediation diff: %s", secretFilter.sanitize(verdict.summary()).value());
            return false;
        }
        return true;
    }

    private static boolean hasProtectedPathModification(String diff) {
        for (String line : diff.split("\\R")) {
            if (isProtectedHeaderPath(line)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isProtectedHeaderPath(String line) {
        if (line.startsWith("+++ b/") || line.startsWith("--- a/")) {
            return PathGuard.isProtectedAutomationPath(line.substring(6));
        }
        if (line.startsWith("diff --git a/")) {
            int split = line.indexOf(" b/");
            if (split > 13) {
                return PathGuard.isProtectedAutomationPath(line.substring(13, split))
                    || PathGuard.isProtectedAutomationPath(line.substring(split + 3));
            }
        }
        return false;
    }
}
