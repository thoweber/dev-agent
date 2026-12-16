package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;
import java.util.Objects;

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
        approvedPlanJson = Objects.requireNonNullElse(approvedPlanJson, "");
        firstCandidateSha = Objects.requireNonNullElse(firstCandidateSha, "");
        triggerSources = List.copyOf(Objects.requireNonNullElse(triggerSources, List.of()));
        remediationNotes = List.copyOf(Objects.requireNonNullElse(remediationNotes, List.of()));
        summaryMessage = Objects.requireNonNullElse(summaryMessage, "");
    }
}
