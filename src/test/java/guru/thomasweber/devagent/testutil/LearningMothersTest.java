package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LearningMothersTest {

    @Test
    @DisplayName("Given Cycle 5B test mothers - when invoked - then construct valid immutable models")
    void givenCycle5bMothers_whenInvoked_thenBuildValidModels() {
        ImplementationPlan plan = ImplementationPlanMother.simple();
        PostMortemVerdict proposed = PostMortemVerdictMother.proposedNew();
        PostMortemVerdict noRule = PostMortemVerdictMother.noRule();
        LessonRetrospective retro = LessonRetrospectiveMother.proposed("TASK-M-1");
        LessonRetrospective clean = LessonRetrospectiveMother.cleanRun("TASK-M-2");

        assertThat(plan.phases()).isNotEmpty();
        assertThat(proposed.ruleOutcome()).isEqualTo(RuleOutcome.PROPOSED_NEW);
        assertThat(noRule.ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);
        assertThat(retro.taskId()).isEqualTo(TaskId.of("TASK-M-1"));
        assertThat(clean.internalReviewTurns()).isZero();
    }
}
