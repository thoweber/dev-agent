package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.testutil.PullRequestRefMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RemoteDeliveryOutcomeTest {

    @Test
    @DisplayName("Given RemoteDeliveryOutcome builder - when built and copied - then exposes delivery telemetry")
    void givenBuilder_whenBuilt_thenExposesTelemetry() {
        PullRequestRef pr = PullRequestRefMother.ready(77L);
        RemoteDeliveryOutcome outcome = RemoteDeliveryOutcome.builder()
            .executed(true)
            .skipped(false)
            .skipReason("")
            .pullRequest(pr)
            .deliverySucceeded(true)
            .promotedReady(true)
            .humanInterventionRequired(false)
            .ciRemediationTurns(1)
            .sonarFixesApplied(2)
            .resolvedThreads(3)
            .deferredHumanThreads(0)
            .initialPrSha(CommitSha.of("sha-init-1"))
            .finalCommitSha(CommitSha.of("sha-final-2"))
            .remoteRemediationTurns(3)
            .triggerSources(List.of("REMOTE_CI", "SONAR:java:S1144"))
            .summaryMessage("Ready for human review")
            .build();

        assertThat(outcome.executed()).isTrue();
        assertThat(outcome.deliverySucceeded()).isTrue();
        assertThat(outcome.promotedReady()).isTrue();
        assertThat(outcome.pullRequest()).isEqualTo(pr);
        assertThat(outcome.initialPrSha()).contains(CommitSha.of("sha-init-1"));
        assertThat(outcome.finalCommitSha()).contains(CommitSha.of("sha-final-2"));
        assertThat(outcome.remoteRemediationTurns()).isEqualTo(3);
        assertThat(outcome.triggerSources()).containsExactly("REMOTE_CI", "SONAR:java:S1144");
        assertThat(outcome.toBuilder().humanInterventionRequired(true).build().humanInterventionRequired()).isTrue();
    }
}
