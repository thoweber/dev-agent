package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

/**
 * Structured output returned by {@code UniversalArchitectGatekeeperAiService.conductPostMortem} (ADR-017).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record PostMortemVerdict(
    boolean generalizable,
    String rootCauseCategory,
    RuleOutcome ruleOutcome,
    String targetRuleSlug,
    String lessonTitle,
    String lessonMarkdown,
    String ruleTitle,
    String ruleSummary,
    String ruleBody
) {
    public static PostMortemVerdictBuilder builder() {
        return new PostMortemVerdictBuilder()
            .rootCauseCategory("NONE")
            .ruleOutcome(RuleOutcome.NO_RULE)
            .targetRuleSlug("")
            .lessonTitle("")
            .lessonMarkdown("")
            .ruleTitle("")
            .ruleSummary("")
            .ruleBody("");
    }
}
