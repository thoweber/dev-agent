package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.Objects;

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
    public ReviewTriageDecision {
        action = Objects.requireNonNullElse(action, ReviewTriageAction.DEFER_TO_HUMAN);
        summary = Objects.requireNonNullElse(summary, "");
        replyBody = Objects.requireNonNullElse(replyBody, "");
        citedAdrId = Objects.requireNonNullElse(citedAdrId, "");
        targetFilePath = Objects.requireNonNullElse(targetFilePath, "");
    }
}
