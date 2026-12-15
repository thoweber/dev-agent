package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.RuleOutcome;

/**
 * Canonical test data mother for {@link PostMortemVerdict} records.
 */
public final class PostMortemVerdictMother {

    private PostMortemVerdictMother() {
    }

    public static PostMortemVerdict.PostMortemVerdictBuilder builder() {
        return PostMortemVerdict.builder()
            .generalizable(true)
            .rootCauseCategory("CDI_SCOPING")
            .ruleOutcome(RuleOutcome.PROPOSED_NEW)
            .targetRuleSlug("blocking-panache-handler")
            .lessonTitle("Mark blocking Panache handlers with @Blocking")
            .lessonMarkdown("Blocking Panache calls on Vert.x event loops must carry @Blocking.")
            .ruleTitle("Annotate blocking Panache endpoints with @Blocking")
            .ruleSummary("Use @Blocking on synchronous Panache calls")
            .ruleBody("Always annotate blocking Panache handlers with @Blocking.");
    }

    public static PostMortemVerdict proposedNew() {
        return builder().build();
    }

    public static PostMortemVerdict noRule() {
        return builder()
            .generalizable(false)
            .rootCauseCategory("LOCAL_TYPO")
            .ruleOutcome(RuleOutcome.NO_RULE)
            .targetRuleSlug(null)
            .ruleTitle(null)
            .ruleSummary(null)
            .ruleBody(null)
            .build();
    }
}
