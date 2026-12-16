package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.testutil.LessonRetrospectiveMother;
import guru.thomasweber.devagent.testutil.MetricLogMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

class RetrospectivePersistenceServiceTest {

    private final RetrospectivePersistenceService service = new RetrospectivePersistenceService();

    @Test
    @DisplayName("Given uninitialized Panache runtime - when find or saveRetrospective called - then returns graceful defaults")
    void givenUninitializedPanache_whenFindOrSaveRetrospective_thenReturnsGracefulDefaults() {
        assertThat(service.findByProjectAndTask("proj-1", "TASK-1")).isEmpty();

        LessonRetrospective retro = LessonRetrospectiveMother.proposed("TASK-1");
        assertThat(service.saveRetrospective(retro)).isEqualTo(retro);
        assertThatThrownBy(() -> service.saveRetrospective(null))
            .isInstanceOf(NullPointerException.class);
        assertThat(service.saveRetrospective(retro.toBuilder().taskRunId(0L).build()).taskRunId()).isZero();
    }

    @Test
    @DisplayName("Given uninitialized Panache runtime - when saveMetricLog called - then returns graceful defaults")
    void givenUninitializedPanache_whenSaveMetricLog_thenReturnsGracefulDefaults() {
        MetricLog metric = MetricLogMother.retrospective(1L);
        assertThat(service.saveMetricLog(metric)).isEqualTo(metric);
        assertThatThrownBy(() -> service.saveMetricLog(null))
            .isInstanceOf(NullPointerException.class);
        assertThat(service.saveMetricLog(metric.toBuilder().taskRunId(0L).build()).taskRunId()).isZero();
    }

    @Test
    @DisplayName("Given existing LessonRetrospectiveEntity - when findByProjectAndTask called - then maps all fields to domain")
    void givenExistingEntity_whenFindByProjectAndTask_thenMapsToDomain() {
        TaskRunEntity taskRun = new TaskRunEntity();
        taskRun.id = 42L;

        LessonRetrospectiveEntity existingEntity = new LessonRetrospectiveEntity();
        existingEntity.id = 9L;
        existingEntity.projectId = "proj-1";
        existingEntity.taskRun = taskRun;
        existingEntity.taskId = "TASK-9";
        existingEntity.firstCandidateSha = "aaa";
        existingEntity.initialPrSha = "bbb";
        existingEntity.finalCommitSha = "ccc";
        existingEntity.ruleOutcome = RuleOutcome.PROPOSED_NEW;
        existingEntity.createdAt = Instant.parse("2026-12-15T10:00:00Z");

        try (MockedStatic<LessonRetrospectiveEntity> retroMock = mockStatic(LessonRetrospectiveEntity.class)) {
            retroMock.when(() -> LessonRetrospectiveEntity.findByProjectAndTask("proj-1", "TASK-9"))
                .thenReturn(existingEntity);

            Optional<LessonRetrospective> found = service.findByProjectAndTask("proj-1", "TASK-9");

            assertThat(found).isPresent();
            assertThat(found.get().id()).isEqualTo(9L);
            assertThat(found.get().taskRunId()).isEqualTo(42L);
            assertThat(found.get().ruleOutcome()).isEqualTo(RuleOutcome.PROPOSED_NEW);
        }
    }

    @Test
    @DisplayName("Given missing TaskRunEntity - when saveRetrospective called - then returns input without persisting")
    void givenMissingTaskRun_whenSaveRetrospective_thenReturnsUnpersisted() {
        try (MockedStatic<TaskRunEntity> taskRunMock = mockStatic(TaskRunEntity.class)) {
            taskRunMock.when(() -> TaskRunEntity.findByTaskRunId(999L)).thenReturn(null);
            LessonRetrospective missingTaskRun = LessonRetrospectiveMother.proposed("TASK-MISSING").toBuilder()
                .taskRunId(999L)
                .build();

            assertThat(service.saveRetrospective(missingTaskRun)).isEqualTo(missingTaskRun);
        }
    }

    @Test
    @DisplayName("Given existing entity and overlength fields with null ruleOutcome - when saveRetrospective called - then truncates, coalesces, and persists")
    void givenExistingEntity_whenSaveRetrospectiveWithOverlengthFields_thenTruncatesAndCoalesces() {
        TaskRunEntity taskRun = new TaskRunEntity();
        taskRun.id = 42L;

        LessonRetrospectiveEntity existingMock = mock(LessonRetrospectiveEntity.class);
        existingMock.id = 9L;
        existingMock.projectId = "proj-1";
        existingMock.taskId = "TASK-9";
        existingMock.createdAt = Instant.parse("2026-12-15T10:00:00Z");

        try (
            MockedStatic<TaskRunEntity> taskRunMock = mockStatic(TaskRunEntity.class);
            MockedStatic<LessonRetrospectiveEntity> retroMock = mockStatic(LessonRetrospectiveEntity.class)
        ) {
            taskRunMock.when(() -> TaskRunEntity.findByTaskRunId(42L)).thenReturn(taskRun);
            retroMock.when(() -> LessonRetrospectiveEntity.findByProjectAndTask("proj-1", "TASK-9"))
                .thenReturn(existingMock);

            LessonRetrospective input = LessonRetrospectiveMother.proposed("TASK-9").toBuilder()
                .taskRunId(42L)
                .rootCauseCategory("R".repeat(90))
                .triggerSource("T".repeat(200))
                .affectedPaths("P".repeat(600))
                .targetRuleSlug("S".repeat(300))
                .lessonMarkdownPath("L".repeat(600))
                .ruleOutcome(RuleOutcome.NO_RULE)
                .build();

            LessonRetrospective saved = service.saveRetrospective(input);

            assertThat(saved.id()).isEqualTo(9L);
            assertThat(saved.rootCauseCategory()).hasSize(64);
            assertThat(saved.triggerSource()).hasSize(128);
            assertThat(saved.affectedPaths()).hasSize(512);
            assertThat(saved.targetRuleSlug()).hasSize(255);
            assertThat(saved.lessonMarkdownPath()).hasSize(512);
            assertThat(saved.ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);
            verify(existingMock).persist();
        }
    }

    @Test
    @DisplayName("Given absent LessonRetrospectiveEntity and valid MetricLog - when saved - then constructs new entities, persists, and maps to domain")
    void givenNewEntities_whenSaved_thenConstructsPersistsAndMaps() {
        TaskRunEntity taskRun = new TaskRunEntity();
        taskRun.id = 77L;

        try (
            MockedStatic<TaskRunEntity> taskRunMock = mockStatic(TaskRunEntity.class);
            MockedStatic<LessonRetrospectiveEntity> retroMock = mockStatic(LessonRetrospectiveEntity.class);
            MockedConstruction<LessonRetrospectiveEntity> retroCtor = mockConstruction(LessonRetrospectiveEntity.class);
            MockedConstruction<MetricLogEntity> metricCtor = mockConstruction(MetricLogEntity.class)
        ) {
            taskRunMock.when(() -> TaskRunEntity.findByTaskRunId(77L)).thenReturn(taskRun);
            retroMock.when(() -> LessonRetrospectiveEntity.findByProjectAndTask("proj-new", "TASK-NEW"))
                .thenReturn(null);

            LessonRetrospective savedRetro = service.saveRetrospective(
                LessonRetrospectiveMother.proposed("TASK-NEW").toBuilder()
                    .projectId("proj-new")
                    .taskRunId(77L)
                    .build()
            );
            MetricLog savedMetric = service.saveMetricLog(MetricLogMother.retrospective(77L));

            assertThat(savedRetro.taskRunId()).isEqualTo(77L);
            assertThat(savedRetro.projectId()).isEqualTo("proj-new");
            verify(retroCtor.constructed().getFirst()).persist();

            assertThat(savedMetric.taskRunId()).isEqualTo(77L);
            assertThat(savedMetric.phaseName()).isEqualTo("RETROSPECTIVE_POSTMORTEM");
            assertThat(savedMetric.modelName()).isEqualTo("architect-gate");
            verify(metricCtor.constructed().getFirst()).persist();

            LessonRetrospective blankSaved = service.saveRetrospective(
                LessonRetrospectiveMother.cleanRun("TASK-NEW").toBuilder()
                    .projectId("proj-new")
                    .taskRunId(77L)
                    .firstCandidateSha("")
                    .initialPrSha("")
                    .finalCommitSha("")
                    .rootCauseCategory("")
                    .build()
            );
            assertThat(blankSaved.firstCandidateSha()).isEqualTo("HEAD");
            assertThat(blankSaved.initialPrSha()).isEqualTo("HEAD");
            assertThat(blankSaved.finalCommitSha()).isEqualTo("HEAD");
            assertThat(blankSaved.rootCauseCategory()).isEqualTo("NONE");

            MetricLog blankMetric = service.saveMetricLog(
                MetricLogMother.retrospective(77L).toBuilder()
                    .phaseName("")
                    .modelName("")
                    .build()
            );
            assertThat(blankMetric.phaseName()).isEqualTo("EXECUTION");
            assertThat(blankMetric.modelName()).isEqualTo("unknown");
        }
    }
}
