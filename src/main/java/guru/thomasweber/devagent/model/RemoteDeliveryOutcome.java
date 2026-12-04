package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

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
    String summaryMessage
) {
}
