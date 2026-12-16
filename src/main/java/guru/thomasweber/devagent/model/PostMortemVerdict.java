package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.Objects;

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
    public PostMortemVerdict {
        rootCauseCategory = Objects.requireNonNullElse(rootCauseCategory, "NONE");
        ruleOutcome = Objects.requireNonNullElse(ruleOutcome, RuleOutcome.NO_RULE);
        targetRuleSlug = Objects.requireNonNullElse(targetRuleSlug, "");
        lessonTitle = Objects.requireNonNullElse(lessonTitle, "");
        lessonMarkdown = Objects.requireNonNullElse(lessonMarkdown, "");
        ruleTitle = Objects.requireNonNullElse(ruleTitle, "");
        ruleSummary = Objects.requireNonNullElse(ruleSummary, "");
        ruleBody = Objects.requireNonNullElse(ruleBody, "");
    }
}
