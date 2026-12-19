package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Encapsulated persistence adapter for {@link LessonRetrospectiveEntity} and {@link MetricLogEntity}
 * keeping JPA/Panache entities strictly quarantined inside {@code entity/} (ADR-012, ADR-017).
 */
@ApplicationScoped
@RegisterForReflection
public class RetrospectivePersistenceService {

    private static final Logger LOG = Logger.getLogger(RetrospectivePersistenceService.class);

    @Transactional
    public Optional<LessonRetrospective> findByProjectAndTask(ProjectId projectId, TaskId taskId) {
        try {
            LessonRetrospectiveEntity entity = LessonRetrospectiveEntity.findByProjectAndTask(
                projectId.idString(),
                taskId.value()
            );
            return Optional.ofNullable(entity).map(RetrospectivePersistenceService::toDomain);
        } catch (IllegalStateException | NullPointerException _) {
            return Optional.empty();
        }
    }

    @Transactional
    public LessonRetrospective saveRetrospective(LessonRetrospective retrospective) {
        if (retrospective.taskRunId() <= 0) {
            return retrospective;
        }
        try {
            TaskRunEntity taskRun = TaskRunEntity.findByTaskRunId(retrospective.taskRunId());
            if (isNull(taskRun)) {
                return retrospective;
            }
            String projectId = truncate(retrospective.projectId().idString(), 128);
            String taskId = truncate(retrospective.taskId().value(), 128);
            LessonRetrospectiveEntity entity = LessonRetrospectiveEntity.findByProjectAndTask(projectId, taskId);
            if (isNull(entity)) {
                entity = new LessonRetrospectiveEntity();
                entity.projectId = projectId;
                entity.taskId = taskId;
                entity.createdAt = retrospective.createdAt();
            }
            entity.taskRun = taskRun;
            entity.prNumber = retrospective.prNumber();
            String firstSha = retrospective.firstCandidateSha().map(CommitSha::value).orElse("HEAD");
            String initialSha = retrospective.initialPrSha().map(CommitSha::value).orElse(firstSha);
            String finalSha = retrospective.finalCommitSha().map(CommitSha::value).orElse(initialSha);
            entity.firstCandidateSha = truncate(firstSha, 64);
            entity.initialPrSha = truncate(initialSha, 64);
            entity.finalCommitSha = truncate(finalSha, 64);
            entity.internalReviewTurns = retrospective.internalReviewTurns();
            entity.remoteRemediationTurns = retrospective.remoteRemediationTurns();
            entity.generalizable = retrospective.generalizable();
            entity.rootCauseCategory = truncate(defaultIfBlank(retrospective.rootCauseCategory(), "NONE"), 64);
            entity.triggerSource = truncate(retrospective.triggerSource(), 128);
            entity.affectedPaths = truncate(retrospective.affectedPaths(), 512);
            entity.ruleOutcome = retrospective.ruleOutcome();
            entity.targetRuleSlug = truncate(retrospective.targetRuleSlug(), 255);
            entity.lessonMarkdownPath = truncate(retrospective.lessonMarkdownPath(), 512);
            entity.bm25RetrievalCount = retrospective.bm25RetrievalCount();
            entity.reviewedAt = retrospective.reviewedAt();
            entity.persist();
            return toDomain(entity);
        } catch (IllegalStateException | NullPointerException e) {
            LOG.debugf(e, "Panache runtime uninitialized during saveRetrospective: %s", e.getMessage());
            return retrospective;
        }
    }

    @Transactional
    public MetricLog saveMetricLog(MetricLog metricLog) {
        if (metricLog.taskRunId() <= 0) {
            return metricLog;
        }
        try {
            MetricLogEntity entity = new MetricLogEntity();
            entity.taskRunId = metricLog.taskRunId();
            entity.phaseName = defaultIfBlank(metricLog.phaseName(), "EXECUTION");
            entity.cognitivePhase = metricLog.cognitivePhase();
            entity.modelName = defaultIfBlank(metricLog.modelName(), "unknown");
            entity.promptTokens = metricLog.promptTokens();
            entity.completionTokens = metricLog.completionTokens();
            entity.costUsd = metricLog.costUsd();
            entity.cacheHit = metricLog.cacheHit();
            entity.retrievedAdrs = metricLog.retrievedAdrs();
            entity.createdAt = metricLog.createdAt();
            entity.persist();
            return toDomain(entity);
        } catch (IllegalStateException | NullPointerException e) {
            LOG.debugf(e, "Panache runtime uninitialized during saveMetricLog: %s", e.getMessage());
            return metricLog;
        }
    }

    private static LessonRetrospective toDomain(LessonRetrospectiveEntity entity) {
        long taskRunId = 0L;
        if (nonNull(entity.taskRun)) {
            taskRunId = Objects.requireNonNullElse(entity.taskRun.id, 0L);
        }
        int prNumber = Objects.requireNonNullElse(entity.prNumber, 0);
        return LessonRetrospective.builder()
            .id(Objects.requireNonNullElse(entity.id, 0L))
            .projectId(ProjectId.parseOrFromCoordinate(Objects.requireNonNullElse(entity.projectId, "")))
            .taskRunId(taskRunId)
            .taskId(TaskId.of(Objects.requireNonNullElse(entity.taskId, "")))
            .prNumber(prNumber)
            .firstCandidateSha(parseShaOrNull(entity.firstCandidateSha))
            .initialPrSha(parseShaOrNull(entity.initialPrSha))
            .finalCommitSha(parseShaOrNull(entity.finalCommitSha))
            .internalReviewTurns(entity.internalReviewTurns)
            .remoteRemediationTurns(entity.remoteRemediationTurns)
            .generalizable(entity.generalizable)
            .rootCauseCategory(Objects.requireNonNullElse(entity.rootCauseCategory, ""))
            .triggerSource(Objects.requireNonNullElse(entity.triggerSource, ""))
            .affectedPaths(Objects.requireNonNullElse(entity.affectedPaths, ""))
            .ruleOutcome(Objects.requireNonNullElse(entity.ruleOutcome, RuleOutcome.NO_RULE))
            .targetRuleSlug(Objects.requireNonNullElse(entity.targetRuleSlug, ""))
            .lessonMarkdownPath(Objects.requireNonNullElse(entity.lessonMarkdownPath, ""))
            .bm25RetrievalCount(entity.bm25RetrievalCount)
            .createdAt(Objects.requireNonNullElse(entity.createdAt, Instant.EPOCH))
            .reviewedAt(Objects.requireNonNullElse(entity.reviewedAt, Instant.EPOCH))
            .build();
    }

    private static MetricLog toDomain(MetricLogEntity entity) {
        return MetricLog.builder()
            .id(Objects.requireNonNullElse(entity.id, 0L))
            .taskRunId(Objects.requireNonNullElse(entity.taskRunId, 0L))
            .phaseName(Objects.requireNonNullElse(entity.phaseName, ""))
            .cognitivePhase(Objects.requireNonNullElse(entity.cognitivePhase, CognitivePhase.PLANNING))
            .modelName(Objects.requireNonNullElse(entity.modelName, ""))
            .promptTokens(entity.promptTokens)
            .completionTokens(entity.completionTokens)
            .costUsd(Objects.requireNonNullElse(entity.costUsd, BigDecimal.ZERO))
            .cacheHit(entity.cacheHit)
            .retrievedAdrs(Objects.requireNonNullElse(entity.retrievedAdrs, ""))
            .createdAt(Objects.requireNonNullElse(entity.createdAt, Instant.EPOCH))
            .build();
    }

    private static @Nullable CommitSha parseShaOrNull(@Nullable String raw) {
        if (isNull(raw) || raw.isBlank()) {
            return null;
        }
        return CommitSha.of(raw);
    }

    private static String defaultIfBlank(String value, String fallback) {
        if (value.isBlank()) {
            return fallback;
        }
        return value;
    }

    private static String truncate(String value, int maxLen) {
        if (value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }
}
