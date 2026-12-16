package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;
import java.util.Objects;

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
        skipReason = Objects.requireNonNullElse(skipReason, "");
        pullRequest = Objects.requireNonNullElseGet(pullRequest, () -> PullRequestRef.builder().build());
        initialPrSha = Objects.requireNonNullElse(initialPrSha, "");
        finalCommitSha = Objects.requireNonNullElse(finalCommitSha, "");
        triggerSources = List.copyOf(Objects.requireNonNullElse(triggerSources, List.of()));
        summaryMessage = Objects.requireNonNullElse(summaryMessage, "");
    }
}
