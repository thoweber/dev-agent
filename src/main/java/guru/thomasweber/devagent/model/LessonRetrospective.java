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
}
