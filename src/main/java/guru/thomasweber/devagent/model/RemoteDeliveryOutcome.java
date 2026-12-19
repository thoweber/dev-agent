package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/**
 * Terminal summary of the automated remote delivery, quality gate healing, and review triage workflow.
 */
@RegisterForReflection
@Getter
@Accessors(fluent = true)
@EqualsAndHashCode
@ToString
@Builder(toBuilder = true)
public final class RemoteDeliveryOutcome {

    private final boolean executed;
    private final boolean skipped;
    private final String skipReason;
    private final PullRequestRef pullRequest;
    private final boolean deliverySucceeded;
    private final boolean promotedReady;
    private final boolean humanInterventionRequired;
    private final int ciRemediationTurns;
    private final int sonarFixesApplied;
    private final int resolvedThreads;
    private final int deferredHumanThreads;
    private final @Nullable CommitSha initialPrSha;
    private final @Nullable CommitSha finalCommitSha;
    private final int remoteRemediationTurns;
    private final List<String> triggerSources;
    private final String summaryMessage;

    @SuppressWarnings({"java:S107", "java:S1144"})
    private RemoteDeliveryOutcome(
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
        @Nullable CommitSha initialPrSha,
        @Nullable CommitSha finalCommitSha,
        int remoteRemediationTurns,
        List<String> triggerSources,
        String summaryMessage
    ) {
        this.executed = executed;
        this.skipped = skipped;
        this.skipReason = skipReason;
        this.pullRequest = pullRequest;
        this.deliverySucceeded = deliverySucceeded;
        this.promotedReady = promotedReady;
        this.humanInterventionRequired = humanInterventionRequired;
        this.ciRemediationTurns = ciRemediationTurns;
        this.sonarFixesApplied = sonarFixesApplied;
        this.resolvedThreads = resolvedThreads;
        this.deferredHumanThreads = deferredHumanThreads;
        this.initialPrSha = initialPrSha;
        this.finalCommitSha = finalCommitSha;
        this.remoteRemediationTurns = remoteRemediationTurns;
        this.triggerSources = List.copyOf(triggerSources);
        this.summaryMessage = summaryMessage;
    }

    public Optional<CommitSha> initialPrSha() {
        return Optional.ofNullable(initialPrSha);
    }

    public Optional<CommitSha> finalCommitSha() {
        return Optional.ofNullable(finalCommitSha);
    }

    public static RemoteDeliveryOutcomeBuilder builder() {
        return new RemoteDeliveryOutcomeBuilder()
            .skipReason("")
            .pullRequest(PullRequestRef.builder().build())
            .triggerSources(List.of())
            .summaryMessage("");
    }
}
