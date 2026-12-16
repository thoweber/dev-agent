package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.workspace.GitWorktreeService;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Coordinates verified remote branch publishing: runs {@link PrePushChangeVerifier} before committing
 * and pushing worktree changes, or rolls back unverified edits safely to base commit (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class VerifiedBranchPublisher {

    public enum VerificationOutcome {
        REJECTED_ROLLED_BACK,
        NO_CHANGES,
        COMMITTED_AND_PUSHED
    }

    private final PrePushChangeVerifier changeVerifier;
    private final GitWorktreeService gitWorktreeService;

    @Inject
    public VerifiedBranchPublisher(
        PrePushChangeVerifier changeVerifier,
        GitWorktreeService gitWorktreeService
    ) {
        this.gitWorktreeService = Objects.requireNonNullElseGet(gitWorktreeService, GitWorktreeService::new);
        this.changeVerifier = Objects.requireNonNullElseGet(
            changeVerifier,
            () -> new PrePushChangeVerifier(this.gitWorktreeService)
        );
    }

    public VerifiedBranchPublisher(GitWorktreeService gitWorktreeService) {
        this.gitWorktreeService = Objects.requireNonNull(gitWorktreeService, "gitWorktreeService must not be null");
        this.changeVerifier = new PrePushChangeVerifier(this.gitWorktreeService);
    }

    public VerificationOutcome verifyCommitAndPush(
        Path worktreePath,
        String targetDir,
        String currentSha,
        String formattedAdrs,
        String commitMessage,
        String branch
    ) {
        if (!changeVerifier.verifyChanges(worktreePath, targetDir, currentSha, formattedAdrs)) {
            rollbackSafely(worktreePath, currentSha, targetDir);
            return VerificationOutcome.REJECTED_ROLLED_BACK;
        }
        boolean committed = gitWorktreeService.commitChanges(worktreePath, commitMessage);
        if (!committed) {
            return VerificationOutcome.NO_CHANGES;
        }
        gitWorktreeService.pushBranch(worktreePath, branch);
        return VerificationOutcome.COMMITTED_AND_PUSHED;
    }

    public String resolveCurrentCommit(Path worktreePath) {
        return gitWorktreeService.resolveCurrentCommit(worktreePath);
    }

    public void rollbackSafely(Path worktreePath, String baseSha, String targetDir) {
        Objects.requireNonNull(worktreePath, "worktreePath must not be null");
        if (baseSha.isBlank()) {
            return;
        }
        gitWorktreeService.resetToBase(worktreePath, baseSha, targetDir);
    }
}
