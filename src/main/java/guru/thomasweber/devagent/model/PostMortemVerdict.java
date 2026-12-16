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
    public static class PostMortemVerdictBuilder {
        private String rootCauseCategory = "NONE";
        private RuleOutcome ruleOutcome = RuleOutcome.NO_RULE;
        private String targetRuleSlug = "";
        private String lessonTitle = "";
        private String lessonMarkdown = "";
        private String ruleTitle = "";
        private String ruleSummary = "";
        private String ruleBody = "";
    }
}
