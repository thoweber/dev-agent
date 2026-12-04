package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.workspace.GitWorktreeService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class VerifiedBranchPublisherTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given rollbackSafely with null or blank inputs - when called - then returns safely without git calls")
    void givenNullOrBlankRollbackInputs_whenCalled_thenSkipsGitReset() {
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        VerifiedBranchPublisher publisher = new VerifiedBranchPublisher(verifier, worktreeService);

        publisher.rollbackSafely(null, "sha-1", "target-agent");
        publisher.rollbackSafely(tempDir, null, "target-agent");
        publisher.rollbackSafely(tempDir, "   ", "target-agent");

        verifyNoInteractions(worktreeService);

        publisher.rollbackSafely(tempDir, "sha-1", "target-agent");
        verify(worktreeService).resetToBase(tempDir, "sha-1", "target-agent");
    }

    @Test
    @DisplayName("Given verifyCommitAndPush - when verified and pushed vs no changes vs rejected - then returns accurate outcomes")
    void givenVerificationOutcomes_whenVerifyCommitAndPush_thenReturnsExpectedOutcome() {
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        VerifiedBranchPublisher publisher = new VerifiedBranchPublisher(verifier, worktreeService);

        when(verifier.verifyChanges(tempDir, "target-agent", "sha-1", "adrs"))
            .thenReturn(false)
            .thenReturn(true)
            .thenReturn(true);
        when(worktreeService.commitChanges(tempDir, "msg"))
            .thenReturn(false)
            .thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-2");

        assertThat(publisher.verifyCommitAndPush(tempDir, "target-agent", "sha-1", "adrs", "msg", "branch"))
            .isEqualTo(VerifiedBranchPublisher.VerificationOutcome.REJECTED_ROLLED_BACK);
        assertThat(publisher.verifyCommitAndPush(tempDir, "target-agent", "sha-1", "adrs", "msg", "branch"))
            .isEqualTo(VerifiedBranchPublisher.VerificationOutcome.NO_CHANGES);
        assertThat(publisher.verifyCommitAndPush(tempDir, "target-agent", "sha-1", "adrs", "msg", "branch"))
            .isEqualTo(VerifiedBranchPublisher.VerificationOutcome.COMMITTED_AND_PUSHED);
        assertThat(publisher.resolveCurrentCommit(tempDir)).isEqualTo("sha-2");
    }
}
