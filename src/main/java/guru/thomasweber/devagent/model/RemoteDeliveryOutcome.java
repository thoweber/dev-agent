package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;

/**
 * Terminal summary of the automated remote delivery, quality gate healing, and review triage workflow.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record RemoteDeliveryOutcome(
    boolean executed,
    boolean skipped,
    String skipReason,
    PullRequestRef pullRequest,
    boolean deliverySucceeded,
    boolean promotedReady,
    boolean humanInterventionRequired,
    int ciRemediationTurns,
    int sonarFixesApplied,
    int resolvedThreads,
    int deferredHumanThreads,
    String initialPrSha,
    String finalCommitSha,
    int remoteRemediationTurns,
    List<String> triggerSources,
    String summaryMessage
) {
    public RemoteDeliveryOutcome {
        triggerSources = List.copyOf(triggerSources);
    }

    public static class RemoteDeliveryOutcomeBuilder {
        private String skipReason = "";
        private PullRequestRef pullRequest = PullRequestRef.builder().build();
        private String initialPrSha = "";
        private String finalCommitSha = "";
        private List<String> triggerSources = List.of();
        private String summaryMessage = "";
    }
}
