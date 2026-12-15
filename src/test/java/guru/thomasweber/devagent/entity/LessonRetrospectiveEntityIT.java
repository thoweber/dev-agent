package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskStatus;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@QuarkusTest
class LessonRetrospectiveEntityIT {

    @Inject
    RetrospectivePersistenceService retrospectivePersistenceService;

    @BeforeEach
    void cleanDatabase() {
        QuarkusTransaction.requiringNew().run(LessonRetrospectiveEntityIT::deleteAll);
    }

    private static void deleteAll() {
        LessonRetrospectiveEntity.deleteAll();
        MetricLogEntity.deleteAll();
        StepAuditEntity.deleteAll();
        TaskRunEntity.deleteAll();
    }

    @Test
    @DisplayName("Given TaskRunEntity and LessonRetrospective - when persisted and queried via service - then enforces constraints and cascades")
    void givenTaskRunAndRetrospective_whenPersisted_thenSavesAndCascades() {
        Instant now = Instant.parse("2026-12-15T12:00:00Z");

        Long taskRunId = QuarkusTransaction.requiringNew().call(() -> {
            TaskRunEntity run = new TaskRunEntity();
            run.projectId = "proj-it-1";
            run.taskId = "TASK-RETRO-1";
            run.status = TaskStatus.COMPLETED;
            run.currentPhase = "COMPLETED";
            run.createdAt = now;
            run.updatedAt = now;
            run.persist();
            return run.id;
        });

        LessonRetrospective saved = retrospectivePersistenceService.saveRetrospective(
            LessonRetrospective.builder()
                .projectId("proj-it-1")
                .taskRunId(taskRunId)
                .taskId("TASK-RETRO-1")
                .prNumber(77)
                .firstCandidateSha("1111111111111111111111111111111111111111")
                .initialPrSha("2222222222222222222222222222222222222222")
                .finalCommitSha("3333333333333333333333333333333333333333")
                .internalReviewTurns(1)
                .remoteRemediationTurns(2)
                .generalizable(true)
                .rootCauseCategory("CDI_SCOPING")
                .triggerSource("ARCHITECT_GATE,SONAR:java:S1144")
                .affectedPaths("src/main/java/OrderResource.java")
                .ruleOutcome(RuleOutcome.PROPOSED_NEW)
                .targetRuleSlug("blocking-panache")
                .lessonMarkdownPath(".agents/lessons/TASK-RETRO-1.md")
                .bm25RetrievalCount(0)
                .createdAt(now)
                .build()
        );

        assertThat(saved.id()).isNotNull();
        Optional<LessonRetrospective> found = retrospectivePersistenceService.findByProjectAndTask("proj-it-1", "TASK-RETRO-1");
        assertThat(found).isPresent();
        assertThat(found.get().ruleOutcome()).isEqualTo(RuleOutcome.PROPOSED_NEW);
        assertThat(found.get().prNumber()).isEqualTo(77);

        MetricLog metric = retrospectivePersistenceService.saveMetricLog(
            MetricLog.builder()
                .taskRunId(taskRunId)
                .phaseName("RETROSPECTIVE_POSTMORTEM")
                .cognitivePhase(CognitivePhase.RETROSPECTIVE)
                .modelName("architect-gate")
                .promptTokens(500)
                .completionTokens(150)
                .costUsd(new BigDecimal("0.001200"))
                .cacheHit(false)
                .retrievedAdrs("ADR-017")
                .createdAt(now)
                .build()
        );
        assertThat(metric.id()).isNotNull();
        assertThat(metric.cognitivePhase()).isEqualTo(CognitivePhase.RETROSPECTIVE);

        // Verify ON DELETE CASCADE removes child lesson_retrospectives row when TaskRunEntity is deleted
        QuarkusTransaction.requiringNew().run(() -> TaskRunEntity.deleteById(taskRunId));
        assertThat(retrospectivePersistenceService.findByProjectAndTask("proj-it-1", "TASK-RETRO-1")).isEmpty();
    }

    @Test
    @DisplayName("Given duplicate (project_id, task_id) insert - when persisted - then violates unique constraint")
    void givenDuplicateProjectAndTask_whenPersistedDirectly_thenThrowsPersistenceException() {
        Instant now = Instant.now();
        Long taskRunId = QuarkusTransaction.requiringNew().call(() -> {
            TaskRunEntity run = new TaskRunEntity();
            run.projectId = "proj-dup";
            run.taskId = "TASK-DUP";
            run.status = TaskStatus.COMPLETED;
            run.currentPhase = "COMPLETED";
            run.createdAt = now;
            run.updatedAt = now;
            run.persist();
            return run.id;
        });

        QuarkusTransaction.requiringNew().run(() -> {
            LessonRetrospectiveEntity e1 = createEntity(taskRunId, "proj-dup", "TASK-DUP", now);
            e1.persistAndFlush();
        });

        assertThatThrownBy(() -> QuarkusTransaction.requiringNew().run(() -> {
            LessonRetrospectiveEntity e2 = createEntity(taskRunId, "proj-dup", "TASK-DUP", now);
            e2.persistAndFlush();
        })).isInstanceOf(RuntimeException.class);
    }

    private static LessonRetrospectiveEntity createEntity(Long taskRunId, String projectId, String taskId, Instant now) {
        LessonRetrospectiveEntity entity = new LessonRetrospectiveEntity();
        entity.projectId = projectId;
        entity.taskRun = TaskRunEntity.findById(taskRunId);
        entity.taskId = taskId;
        entity.firstCandidateSha = "aaa";
        entity.initialPrSha = "aaa";
        entity.finalCommitSha = "bbb";
        entity.internalReviewTurns = 1;
        entity.remoteRemediationTurns = 0;
        entity.generalizable = false;
        entity.rootCauseCategory = "NONE";
        entity.ruleOutcome = RuleOutcome.NO_RULE;
        entity.bm25RetrievalCount = 0;
        entity.createdAt = now;
        return entity;
    }
}
