package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable domain model mirroring {@code lesson_retrospectives} persistence records (ADR-012, ADR-017).
 */
@RegisterForReflection
@Getter
@Accessors(fluent = true)
@EqualsAndHashCode
@ToString
@Builder(toBuilder = true)
public final class LessonRetrospective {

    private static final ProjectId DEFAULT_PROJECT_ID = ProjectId.fromCoordinate("unknown");
    private static final TaskId DEFAULT_TASK_ID = TaskId.of("TASK-000");

    private final Long id;
    private final ProjectId projectId;
    private final Long taskRunId;
    private final TaskId taskId;
    private final Integer prNumber;
    private final @Nullable CommitSha firstCandidateSha;
    private final @Nullable CommitSha initialPrSha;
    private final @Nullable CommitSha finalCommitSha;
    private final int internalReviewTurns;
    private final int remoteRemediationTurns;
    private final boolean generalizable;
    private final String rootCauseCategory;
    private final String triggerSource;
    private final String affectedPaths;
    private final RuleOutcome ruleOutcome;
    private final String targetRuleSlug;
    private final String lessonMarkdownPath;
    private final int bm25RetrievalCount;
    private final Instant createdAt;
    private final Instant reviewedAt;

    @SuppressWarnings({"java:S107", "java:S1144"})
    private LessonRetrospective(
        Long id,
        ProjectId projectId,
        Long taskRunId,
        TaskId taskId,
        Integer prNumber,
        @Nullable CommitSha firstCandidateSha,
        @Nullable CommitSha initialPrSha,
        @Nullable CommitSha finalCommitSha,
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
        this.id = id;
        this.projectId = Objects.requireNonNull(projectId, "projectId must not be null");
        this.taskRunId = taskRunId;
        this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
        this.prNumber = prNumber;
        this.firstCandidateSha = firstCandidateSha;
        this.initialPrSha = initialPrSha;
        this.finalCommitSha = finalCommitSha;
        this.internalReviewTurns = internalReviewTurns;
        this.remoteRemediationTurns = remoteRemediationTurns;
        this.generalizable = generalizable;
        this.rootCauseCategory = rootCauseCategory;
        this.triggerSource = triggerSource;
        this.affectedPaths = affectedPaths;
        this.ruleOutcome = ruleOutcome;
        this.targetRuleSlug = targetRuleSlug;
        this.lessonMarkdownPath = lessonMarkdownPath;
        this.bm25RetrievalCount = bm25RetrievalCount;
        this.createdAt = createdAt;
        this.reviewedAt = reviewedAt;
    }

    public Optional<CommitSha> firstCandidateSha() {
        return Optional.ofNullable(firstCandidateSha);
    }

    public Optional<CommitSha> initialPrSha() {
        return Optional.ofNullable(initialPrSha);
    }

    public Optional<CommitSha> finalCommitSha() {
        return Optional.ofNullable(finalCommitSha);
    }

    public static LessonRetrospectiveBuilder builder() {
        return new LessonRetrospectiveBuilder()
            .id(0L)
            .projectId(DEFAULT_PROJECT_ID)
            .taskRunId(0L)
            .taskId(DEFAULT_TASK_ID)
            .prNumber(0)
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
