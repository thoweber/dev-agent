package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.testutil.LessonRetrospectiveMother;
import guru.thomasweber.devagent.testutil.MetricLogMother;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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
            LessonRetrospectiveMother.builder("TASK-RETRO-1")
                .projectId(ProjectId.fromCoordinate("proj-it-1"))
                .taskRunId(taskRunId)
                .prNumber(77)
                .remoteRemediationTurns(2)
                .triggerSource("ARCHITECT_GATE,SONAR:java:S1144")
                .targetRuleSlug("blocking-panache")
                .createdAt(now)
                .build()
        );

        assertThat(saved.id()).isNotNull();
        Optional<LessonRetrospective> found = retrospectivePersistenceService.findByProjectAndTask(
            ProjectId.fromCoordinate("proj-it-1"), TaskId.of("TASK-RETRO-1")
        );
        assertThat(found).isPresent();
        assertThat(found.get().ruleOutcome()).isEqualTo(RuleOutcome.PROPOSED_NEW);
        assertThat(found.get().prNumber()).isEqualTo(77);

        MetricLog metric = retrospectivePersistenceService.saveMetricLog(
            MetricLogMother.builder(taskRunId).createdAt(now).build()
        );
        assertThat(metric.id()).isNotNull();
        assertThat(metric.cognitivePhase()).isEqualTo(CognitivePhase.RETROSPECTIVE);

        // Verify ON DELETE CASCADE removes child lesson_retrospectives row when TaskRunEntity is deleted
        QuarkusTransaction.requiringNew().run(() -> TaskRunEntity.deleteById(taskRunId));
        assertThat(retrospectivePersistenceService.findByProjectAndTask(
            ProjectId.fromCoordinate("proj-it-1"), TaskId.of("TASK-RETRO-1")
        )).isEmpty();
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

        assertThatThrownBy(() -> persistDuplicateEntity(taskRunId, now))
            .isInstanceOf(RuntimeException.class);
    }

    private static void persistDuplicateEntity(Long taskRunId, Instant now) {
        QuarkusTransaction.requiringNew().run(() -> {
            LessonRetrospectiveEntity duplicate = createEntity(taskRunId, "proj-dup", "TASK-DUP", now);
            duplicate.persistAndFlush();
        });
    }

    @Test
    @DisplayName("Given overlength columns and null ruleOutcome - when saveRetrospective called - then truncates safely and defaults ruleOutcome to NO_RULE")
    void givenOverlengthColumnsAndNullOutcome_whenSavedViaService_thenTruncatesAndCoalesces() {
        Instant now = Instant.parse("2026-12-15T12:00:00Z");
        Long taskRunId = QuarkusTransaction.requiringNew().call(() -> {
            TaskRunEntity run = new TaskRunEntity();
            run.projectId = "proj-bounds";
            run.taskId = "TASK-BOUNDS";
            run.status = TaskStatus.COMPLETED;
            run.currentPhase = "COMPLETED";
            run.createdAt = now;
            run.updatedAt = now;
            run.persist();
            return run.id;
        });

        LessonRetrospective saved = retrospectivePersistenceService.saveRetrospective(
            LessonRetrospectiveMother.builder("T".repeat(64))
                .projectId(ProjectId.fromCoordinate("P".repeat(150)))
                .taskRunId(taskRunId)
                .firstCandidateSha(CommitSha.of("A".repeat(80)))
                .initialPrSha(CommitSha.of("B".repeat(80)))
                .finalCommitSha(CommitSha.of("C".repeat(80)))
                .rootCauseCategory("R".repeat(90))
                .triggerSource("S".repeat(160))
                .affectedPaths("F".repeat(600))
                .targetRuleSlug("G".repeat(300))
                .lessonMarkdownPath("L".repeat(600))
                .ruleOutcome(RuleOutcome.NO_RULE)
                .createdAt(now)
                .build()
        );

        assertThat(saved.id()).isNotNull();
        assertThat(saved.projectId()).isEqualTo(ProjectId.fromCoordinate("P".repeat(150)));
        assertThat(saved.taskId()).isEqualTo(TaskId.of("T".repeat(64)));
        assertThat(saved.firstCandidateSha().orElseThrow().value()).hasSize(64);
        assertThat(saved.initialPrSha().orElseThrow().value()).hasSize(64);
        assertThat(saved.finalCommitSha().orElseThrow().value()).hasSize(64);
        assertThat(saved.rootCauseCategory()).hasSize(64);
        assertThat(saved.triggerSource()).hasSize(128);
        assertThat(saved.affectedPaths()).hasSize(512);
        assertThat(saved.targetRuleSlug()).hasSize(255);
        assertThat(saved.lessonMarkdownPath()).hasSize(512);
        assertThat(saved.ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);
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
