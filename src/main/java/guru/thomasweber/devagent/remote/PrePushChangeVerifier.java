package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.ArchitectGatekeeper;
import guru.thomasweber.devagent.model.GateVerdict;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;


/**
 * Verifies local worktree modifications via the active {@link BackendBuildService} SPI
 * and {@link ArchitectGatekeeper} invariant evaluation before pushing remote commits (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class PrePushChangeVerifier {

    private static final Logger LOG = Logger.getLogger(PrePushChangeVerifier.class);

    private final Optional<BackendBuildService> buildService;
    private final Optional<ArchitectGatekeeper> architectGatekeeper;
    private final GitWorktreeService gitWorktreeService;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public PrePushChangeVerifier(
        BackendBuildService buildService,
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService,
        SecretRedactionFilter secretFilter
    ) {
        this.buildService = Optional.ofNullable(buildService);
        this.architectGatekeeper = Optional.ofNullable(architectGatekeeper);
        this.gitWorktreeService = Objects.requireNonNullElseGet(gitWorktreeService, GitWorktreeService::new);
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public PrePushChangeVerifier(GitWorktreeService gitWorktreeService) {
        this.buildService = Optional.empty();
        this.architectGatekeeper = Optional.empty();
        this.gitWorktreeService = Objects.requireNonNull(gitWorktreeService, "gitWorktreeService must not be null");
        this.secretFilter = new SecretRedactionFilter();
    }

    public boolean verifyChanges(
        Path worktreePath,
        String targetDir,
        String diffBaseRef,
        String retrievedAdrs
    ) {
        if (!verifyBuildAndTests(worktreePath, targetDir)) {
            return false;
        }
        return verifyArchitectGate(worktreePath, diffBaseRef, retrievedAdrs);
    }

    private boolean verifyBuildAndTests(Path worktreePath, String targetDir) {
        if (buildService.isEmpty() || !buildService.get().hasApplicableBuildSystem(worktreePath)) {
            return true;
        }
        SanitizedLog compileLog = Objects.requireNonNullElseGet(
            buildService.get().compile(worktreePath, "", targetDir),
            () -> SanitizedLog.builder().build()
        );
        if (compileLog.exitCode() != 0 || compileLog.hasErrors()) {
            LOG.warnf("Local compile verification failed before remote push (exit=%d)", compileLog.exitCode());
            return false;
        }
        SanitizedLog testLog = Objects.requireNonNullElseGet(
            buildService.get().test(worktreePath, "", "*Test", targetDir),
            () -> SanitizedLog.builder().build()
        );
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
        String diff = Objects.requireNonNullElse(gitWorktreeService.computeDiffAgainstBase(worktreePath, diffBaseRef), "");
        if (diff.isBlank()) {
            return true;
        }
        if (hasProtectedPathModification(diff)) {
            LOG.warn("Rejected remediation diff modifying protected CI, hook, or wrapper paths.");
            return false;
        }
        if (architectGatekeeper.isEmpty()) {
            return true;
        }
        GateVerdict verdict = Objects.requireNonNullElseGet(
            architectGatekeeper.get().evaluate(diff, retrievedAdrs),
            () -> GateVerdict.builder().approved(true).build()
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
