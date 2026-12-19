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
 * Outcome of local cognitive planning, inner TDD synthesis, pre-commit gating, and internal gatekeeper evaluation.
 */
@RegisterForReflection
@Getter
@Accessors(fluent = true)
@EqualsAndHashCode
@ToString
@Builder(toBuilder = true)
public final class CognitiveExecutionResult {

    private final boolean succeeded;
    private final String approvedPlanJson;
    private final @Nullable CommitSha firstCandidateSha;
    private final int internalReviewTurns;
    private final List<String> triggerSources;
    private final List<String> remediationNotes;
    private final String summaryMessage;

    @SuppressWarnings("java:S1144")
    private CognitiveExecutionResult(
        boolean succeeded,
        String approvedPlanJson,
        @Nullable CommitSha firstCandidateSha,
        int internalReviewTurns,
        List<String> triggerSources,
        List<String> remediationNotes,
        String summaryMessage
    ) {
        this.succeeded = succeeded;
        this.approvedPlanJson = approvedPlanJson;
        this.firstCandidateSha = firstCandidateSha;
        this.internalReviewTurns = internalReviewTurns;
        this.triggerSources = List.copyOf(triggerSources);
        this.remediationNotes = List.copyOf(remediationNotes);
        this.summaryMessage = summaryMessage;
    }

    public Optional<CommitSha> firstCandidateSha() {
        return Optional.ofNullable(firstCandidateSha);
    }

    public static CognitiveExecutionResultBuilder builder() {
        return new CognitiveExecutionResultBuilder()
            .approvedPlanJson("")
            .triggerSources(List.of())
            .remediationNotes(List.of())
            .summaryMessage("");
    }
}
