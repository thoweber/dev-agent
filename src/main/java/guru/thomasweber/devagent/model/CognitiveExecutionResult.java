package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;

/**
 * Outcome of local cognitive planning, inner TDD synthesis, pre-commit gating, and internal gatekeeper evaluation.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record CognitiveExecutionResult(
    boolean succeeded,
    String approvedPlanJson,
    String firstCandidateSha,
    int internalReviewTurns,
    List<String> triggerSources,
    List<String> remediationNotes,
    String summaryMessage
) {
    public CognitiveExecutionResult {
        triggerSources = List.copyOf(triggerSources);
        remediationNotes = List.copyOf(remediationNotes);
    }

    public static CognitiveExecutionResultBuilder builder() {
        return new CognitiveExecutionResultBuilder()
            .approvedPlanJson("")
            .firstCandidateSha("")
            .triggerSources(List.of())
            .remediationNotes(List.of())
            .summaryMessage("");
    }
}
