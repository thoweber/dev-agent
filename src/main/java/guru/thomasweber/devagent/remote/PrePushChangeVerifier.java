package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.ArchitectGatekeeper;
import guru.thomasweber.devagent.model.GateVerdict;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.TargetDir;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;

import static java.util.Objects.isNull;


/**
 * Verifies local worktree modifications via the active {@link BackendBuildService} SPI
 * and {@link ArchitectGatekeeper} invariant evaluation before pushing remote commits (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class PrePushChangeVerifier {

    private static final Logger LOG = Logger.getLogger(PrePushChangeVerifier.class);

    private final @Nullable BackendBuildService buildService;
    private final @Nullable ArchitectGatekeeper architectGatekeeper;
    private final GitWorktreeService gitWorktreeService;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public PrePushChangeVerifier(
        BackendBuildService buildService,
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService,
        SecretRedactionFilter secretFilter
    ) {
        this.buildService = buildService;
        this.architectGatekeeper = architectGatekeeper;
        this.gitWorktreeService = gitWorktreeService;
        this.secretFilter = secretFilter;
    }

    public PrePushChangeVerifier(GitWorktreeService gitWorktreeService) {
        this.buildService = null;
        this.architectGatekeeper = null;
        this.gitWorktreeService = gitWorktreeService;
        this.secretFilter = new SecretRedactionFilter();
    }

    public boolean verifyChanges(
        Path worktreePath,
        TargetDir targetDir,
        String diffBaseRef,
        String retrievedAdrs
    ) {
        if (!verifyBuildAndTests(worktreePath, targetDir)) {
            return false;
        }
        return verifyArchitectGate(worktreePath, diffBaseRef, retrievedAdrs);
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

    private boolean verifyArchitectGate(Path worktreePath, String diffBaseRef, String retrievedAdrs) {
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
        if (isNull(architectGatekeeper)) {
            return true;
        }
        GateVerdict verdict = architectGatekeeper.evaluate(diff, retrievedAdrs);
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
