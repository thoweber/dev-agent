package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;

/**
 * Immutable domain model mirroring {@code lesson_retrospectives} persistence records (ADR-012, ADR-017).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record LessonRetrospective(
    Long id,
    String projectId,
    Long taskRunId,
    String taskId,
    Integer prNumber,
    String firstCandidateSha,
    String initialPrSha,
    String finalCommitSha,
    int internalReviewTurns,
    int remoteRemediationTurns,
    boolean generalizable,
    String rootCauseCategory,
    String triggerSource,
    String affectedPaths,
    RuleOutcome ruleOutcome,
    String targetRuleSlug,
    String lessonMarkdownPath,
    int bm25RetrievalCount,
    Instant createdAt,
    Instant reviewedAt
) {
    public static LessonRetrospectiveBuilder builder() {
        return new LessonRetrospectiveBuilder()
            .id(0L)
            .projectId("")
            .taskRunId(0L)
            .taskId("")
            .prNumber(0)
            .firstCandidateSha("")
            .initialPrSha("")
            .finalCommitSha("")
            .rootCauseCategory("")
            .triggerSource("")
            .affectedPaths("")
            .ruleOutcome(RuleOutcome.NO_RULE)
            .targetRuleSlug("")
            .lessonMarkdownPath("")
            .createdAt(Instant.EPOCH)
            .reviewedAt(Instant.EPOCH);
    }
}
