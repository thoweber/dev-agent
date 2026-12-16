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
    public static class LessonRetrospectiveBuilder {
        private Long id = 0L;
        private String projectId = "";
        private Long taskRunId = 0L;
        private String taskId = "";
        private Integer prNumber = 0;
        private String firstCandidateSha = "";
        private String initialPrSha = "";
        private String finalCommitSha = "";
        private String rootCauseCategory = "";
        private String triggerSource = "";
        private String affectedPaths = "";
        private RuleOutcome ruleOutcome = RuleOutcome.NO_RULE;
        private String targetRuleSlug = "";
        private String lessonMarkdownPath = "";
        private Instant createdAt = Instant.EPOCH;
        private Instant reviewedAt = Instant.EPOCH;
    }
}
