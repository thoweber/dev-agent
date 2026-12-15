package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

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
    public Optional<LessonRetrospective> findByProjectAndTask(String projectId, String taskId) {
        try {
            LessonRetrospectiveEntity entity = LessonRetrospectiveEntity.findByProjectAndTask(projectId, taskId);
            return Optional.ofNullable(entity).map(RetrospectivePersistenceService::toDomain);
        } catch (IllegalStateException | NullPointerException _) {
            return Optional.empty();
        }
    }

    @Transactional
    public LessonRetrospective saveRetrospective(LessonRetrospective retrospective) {
        if (isNull(retrospective) || isNull(retrospective.taskRunId())) {
            return retrospective;
        }
        try {
            TaskRunEntity taskRun = TaskRunEntity.findByTaskRunId(retrospective.taskRunId());
            if (isNull(taskRun)) {
                return retrospective;
            }
            LessonRetrospectiveEntity entity = LessonRetrospectiveEntity.findByProjectAndTask(
                retrospective.projectId(), retrospective.taskId()
            );
            if (isNull(entity)) {
                entity = new LessonRetrospectiveEntity();
                entity.projectId = retrospective.projectId();
                entity.taskId = retrospective.taskId();
                entity.createdAt = Objects.requireNonNullElseGet(retrospective.createdAt(), Instant::now);
            }
            entity.taskRun = taskRun;
            entity.prNumber = retrospective.prNumber();
            entity.firstCandidateSha = Objects.requireNonNullElse(retrospective.firstCandidateSha(), "HEAD");
            entity.initialPrSha = Objects.requireNonNullElse(retrospective.initialPrSha(), entity.firstCandidateSha);
            entity.finalCommitSha = Objects.requireNonNullElse(retrospective.finalCommitSha(), entity.initialPrSha);
            entity.internalReviewTurns = retrospective.internalReviewTurns();
            entity.remoteRemediationTurns = retrospective.remoteRemediationTurns();
            entity.generalizable = retrospective.generalizable();
            entity.rootCauseCategory = Objects.requireNonNullElse(retrospective.rootCauseCategory(), "NONE");
            entity.triggerSource = truncate(retrospective.triggerSource(), 128);
            entity.affectedPaths = truncate(retrospective.affectedPaths(), 512);
            entity.ruleOutcome = retrospective.ruleOutcome();
            entity.targetRuleSlug = truncate(retrospective.targetRuleSlug(), 255);
            entity.lessonMarkdownPath = truncate(retrospective.lessonMarkdownPath(), 512);
            entity.bm25RetrievalCount = retrospective.bm25RetrievalCount();
            entity.reviewedAt = retrospective.reviewedAt();
            persistEntity(entity);
            return toDomain(entity);
        } catch (IllegalStateException | NullPointerException e) {
            LOG.debugf(e, "Panache runtime uninitialized during saveRetrospective: %s", e.getMessage());
            return retrospective;
        }
    }

    @Transactional
    public MetricLog saveMetricLog(MetricLog metricLog) {
        if (isNull(metricLog) || isNull(metricLog.taskRunId())) {
            return metricLog;
        }
        try {
            MetricLogEntity entity = new MetricLogEntity();
            entity.taskRunId = metricLog.taskRunId();
            entity.phaseName = Objects.requireNonNullElse(metricLog.phaseName(), "EXECUTION");
            entity.cognitivePhase = metricLog.cognitivePhase();
            entity.modelName = Objects.requireNonNullElse(metricLog.modelName(), "unknown");
            entity.promptTokens = metricLog.promptTokens();
            entity.completionTokens = metricLog.completionTokens();
            entity.costUsd = Objects.requireNonNullElse(metricLog.costUsd(), BigDecimal.ZERO);
            entity.cacheHit = metricLog.cacheHit();
            entity.retrievedAdrs = metricLog.retrievedAdrs();
            entity.createdAt = Objects.requireNonNullElseGet(metricLog.createdAt(), Instant::now);
            persistEntity(entity);
            return toDomain(entity);
        } catch (IllegalStateException | NullPointerException e) {
            LOG.debugf(e, "Panache runtime uninitialized during saveMetricLog: %s", e.getMessage());
            return metricLog;
        }
    }

    void persistEntity(PanacheEntityBase entity) {
        entity.persist();
    }

    private static LessonRetrospective toDomain(LessonRetrospectiveEntity entity) {
        Long taskRunId = nonNull(entity.taskRun) ? entity.taskRun.id : null;
        return LessonRetrospective.builder()
            .id(entity.id)
            .projectId(entity.projectId)
            .taskRunId(taskRunId)
            .taskId(entity.taskId)
            .prNumber(entity.prNumber)
            .firstCandidateSha(entity.firstCandidateSha)
            .initialPrSha(entity.initialPrSha)
            .finalCommitSha(entity.finalCommitSha)
            .internalReviewTurns(entity.internalReviewTurns)
            .remoteRemediationTurns(entity.remoteRemediationTurns)
            .generalizable(entity.generalizable)
            .rootCauseCategory(entity.rootCauseCategory)
            .triggerSource(entity.triggerSource)
            .affectedPaths(entity.affectedPaths)
            .ruleOutcome(entity.ruleOutcome)
            .targetRuleSlug(entity.targetRuleSlug)
            .lessonMarkdownPath(entity.lessonMarkdownPath)
            .bm25RetrievalCount(entity.bm25RetrievalCount)
            .createdAt(entity.createdAt)
            .reviewedAt(entity.reviewedAt)
            .build();
    }

    private static MetricLog toDomain(MetricLogEntity entity) {
        return MetricLog.builder()
            .id(entity.id)
            .taskRunId(entity.taskRunId)
            .phaseName(entity.phaseName)
            .cognitivePhase(entity.cognitivePhase)
            .modelName(entity.modelName)
            .promptTokens(entity.promptTokens)
            .completionTokens(entity.completionTokens)
            .costUsd(entity.costUsd)
            .cacheHit(entity.cacheHit)
            .retrievedAdrs(entity.retrievedAdrs)
            .createdAt(entity.createdAt)
            .build();
    }

    private static String truncate(String value, int maxLen) {
        if (isNull(value) || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }
}
