package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CommitMessage;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.TargetDir;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VerifiedBranchPublisherTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given rollbackSafely with valid CommitSha and TargetDir - when called - then delegates to git reset")
    void givenValidRollbackInputs_whenCalled_thenDelegatesToGitReset() {
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        VerifiedBranchPublisher publisher = new VerifiedBranchPublisher(verifier, worktreeService);

        publisher.rollbackSafely(tempDir, CommitSha.of("sha-1"), TargetDir.DEFAULT);
        verify(worktreeService).resetToBase(tempDir, "sha-1", "target-agent");
    }

    @Test
    @DisplayName("Given verifyCommitAndPush - when verified and pushed vs no changes vs rejected - then returns accurate outcomes")
    void givenVerificationOutcomes_whenVerifyCommitAndPush_thenReturnsExpectedOutcome() {
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        VerifiedBranchPublisher publisher = new VerifiedBranchPublisher(verifier, worktreeService);

        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(false)
            .thenReturn(true)
            .thenReturn(true);
        when(worktreeService.commitChanges(tempDir, "msg"))
            .thenReturn(false)
            .thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-2");

        VerifiedBranchPublisher.PublishRequest publishRequest = VerifiedBranchPublisher.PublishRequest.builder()
            .worktreePath(tempDir)
            .targetDir(TargetDir.DEFAULT)
            .currentSha(CommitSha.of("sha-1"))
            .formattedAdrs("adrs")
            .commitMessage(CommitMessage.of("msg"))
            .branch(BranchName.of("branch"))
            .build();

        assertThat(publisher.verifyCommitAndPush(publishRequest))
            .isEqualTo(VerifiedBranchPublisher.VerificationOutcome.REJECTED_ROLLED_BACK);
        assertThat(publisher.verifyCommitAndPush(publishRequest))
            .isEqualTo(VerifiedBranchPublisher.VerificationOutcome.NO_CHANGES);
        assertThat(publisher.verifyCommitAndPush(publishRequest))
            .isEqualTo(VerifiedBranchPublisher.VerificationOutcome.COMMITTED_AND_PUSHED);
        assertThat(publisher.resolveCurrentCommit(tempDir)).isEqualTo(CommitSha.of("sha-2"));
    }
}
