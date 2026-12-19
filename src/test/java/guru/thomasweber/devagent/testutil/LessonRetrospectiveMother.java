package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;

import java.time.Instant;

/**
 * Canonical test data mother for {@link LessonRetrospective} records.
 */
public final class LessonRetrospectiveMother {

    private LessonRetrospectiveMother() {
    }

    public static LessonRetrospective.LessonRetrospectiveBuilder builder(String taskId) {
        return LessonRetrospective.builder()
            .projectId(ProjectId.fromCoordinate("proj-1"))
            .taskRunId(1L)
            .taskId(TaskId.of(taskId))
            .prNumber(42)
            .firstCandidateSha(CommitSha.of("1111111111111111111111111111111111111111"))
            .initialPrSha(CommitSha.of("2222222222222222222222222222222222222222"))
            .finalCommitSha(CommitSha.of("3333333333333333333333333333333333333333"))
            .internalReviewTurns(1)
            .remoteRemediationTurns(1)
            .generalizable(true)
            .rootCauseCategory("CDI_SCOPING")
            .triggerSource("ARCHITECT_GATE,REMOTE_CI")
            .affectedPaths("src/main/java/OrderResource.java")
            .ruleOutcome(RuleOutcome.PROPOSED_NEW)
            .targetRuleSlug("blocking-panache-handler")
            .lessonMarkdownPath(".agents/lessons/" + taskId + ".md")
            .bm25RetrievalCount(0)
            .createdAt(Instant.parse("2026-12-15T12:00:00Z"))
            .reviewedAt(Instant.EPOCH);
    }

    public static LessonRetrospective proposed(String taskId) {
        return builder(taskId).build();
    }

    public static LessonRetrospective cleanRun(String taskId) {
        return builder(taskId)
            .initialPrSha(CommitSha.of("1111111111111111111111111111111111111111"))
            .finalCommitSha(CommitSha.of("1111111111111111111111111111111111111111"))
            .internalReviewTurns(0)
            .remoteRemediationTurns(0)
            .generalizable(false)
            .rootCauseCategory("NONE")
            .triggerSource("")
            .affectedPaths("")
            .ruleOutcome(RuleOutcome.NO_RULE)
            .targetRuleSlug("")
            .lessonMarkdownPath("")
            .build();
    }
}
