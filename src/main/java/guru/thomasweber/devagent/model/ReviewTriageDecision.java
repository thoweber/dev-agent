package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

/**
 * Structured AI classification verdict for a CodeRabbit review thread.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record ReviewTriageDecision(
    ReviewTriageAction action,
    String summary,
    String replyBody,
    String citedAdrId,
    String targetFilePath
) {
    public static class ReviewTriageDecisionBuilder {
        private ReviewTriageAction action = ReviewTriageAction.DEFER_TO_HUMAN;
        private String summary = "";
        private String replyBody = "";
        private String citedAdrId = "";
        private String targetFilePath = "";
    }
}
