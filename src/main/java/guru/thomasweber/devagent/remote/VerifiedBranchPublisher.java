package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CommitMessage;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.TargetDir;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;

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
        this.gitWorktreeService = gitWorktreeService;
        this.changeVerifier = changeVerifier;
    }

    public VerifiedBranchPublisher(GitWorktreeService gitWorktreeService) {
        this.gitWorktreeService = gitWorktreeService;
        this.changeVerifier = new PrePushChangeVerifier(this.gitWorktreeService);
    }

    public VerificationOutcome verifyCommitAndPush(
        Path worktreePath,
        TargetDir targetDir,
        CommitSha currentSha,
        String formattedAdrs,
        CommitMessage commitMessage,
        BranchName branch
    ) {
        if (!changeVerifier.verifyChanges(worktreePath, targetDir, currentSha.value(), formattedAdrs)) {
            rollbackSafely(worktreePath, currentSha, targetDir);
            return VerificationOutcome.REJECTED_ROLLED_BACK;
        }
        boolean committed = gitWorktreeService.commitChanges(worktreePath, commitMessage.value());
        if (!committed) {
            return VerificationOutcome.NO_CHANGES;
        }
        gitWorktreeService.pushBranch(worktreePath, branch.value());
        return VerificationOutcome.COMMITTED_AND_PUSHED;
    }

    public CommitSha resolveCurrentCommit(Path worktreePath) {
        return CommitSha.of(gitWorktreeService.resolveCurrentCommit(worktreePath));
    }

    public void rollbackSafely(Path worktreePath, CommitSha baseSha, TargetDir targetDir) {
        gitWorktreeService.resetToBase(worktreePath, baseSha.value(), targetDir.value());
    }
}
