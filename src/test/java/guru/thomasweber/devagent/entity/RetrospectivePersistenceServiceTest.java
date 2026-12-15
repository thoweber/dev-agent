package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.testutil.LessonRetrospectiveMother;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;

class RetrospectivePersistenceServiceTest {

    private final RetrospectivePersistenceService service = new RetrospectivePersistenceService();

    @Test
    @DisplayName("Given uninitialized Panache runtime - when find/save invoked - then gracefully returns defaults")
    void givenUninitializedPanache_whenInvoked_thenReturnsGracefulDefaults() {
        assertThat(service.findByProjectAndTask("proj-1", "TASK-1")).isEmpty();

        LessonRetrospective retro = LessonRetrospectiveMother.proposed("TASK-1");
        assertThat(service.saveRetrospective(retro)).isEqualTo(retro);
        assertThat(service.saveRetrospective(null)).isNull();
        assertThat(service.saveRetrospective(retro.toBuilder().taskRunId(null).build()).taskRunId()).isNull();

        MetricLog metric = MetricLog.builder()
            .taskRunId(1L)
            .phaseName("RETROSPECTIVE_POSTMORTEM")
            .cognitivePhase(CognitivePhase.RETROSPECTIVE)
            .modelName("architect-gate")
            .promptTokens(100)
            .completionTokens(50)
            .costUsd(BigDecimal.ONE)
            .cacheHit(false)
            .retrievedAdrs("ADR-017")
            .createdAt(Instant.now())
            .build();
        assertThat(service.saveMetricLog(metric)).isEqualTo(metric);
        assertThat(service.saveMetricLog(null)).isNull();
        assertThat(service.saveMetricLog(metric.toBuilder().taskRunId(null).build()).taskRunId()).isNull();
    }

    @Test
    @DisplayName("Given mocked Panache entities - when findByProjectAndTask and saveRetrospective called - then maps and truncates cleanly")
    void givenMockedEntities_whenSavedAndFound_thenMapsAndTruncates() {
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

        RetrospectivePersistenceService spiedService = spy(service);
        doNothing().when(spiedService).persistEntity(any(PanacheEntityBase.class));

        try (
            MockedStatic<TaskRunEntity> taskRunMock = mockStatic(TaskRunEntity.class);
            MockedStatic<LessonRetrospectiveEntity> retroMock = mockStatic(LessonRetrospectiveEntity.class)
        ) {
            retroMock.when(() -> LessonRetrospectiveEntity.findByProjectAndTask("proj-1", "TASK-9"))
                .thenReturn(existingEntity);
            Optional<LessonRetrospective> found = spiedService.findByProjectAndTask("proj-1", "TASK-9");
            assertThat(found).isPresent();
            assertThat(found.get().taskRunId()).isEqualTo(42L);

            taskRunMock.when(() -> TaskRunEntity.findByTaskRunId(999L)).thenReturn(null);
            LessonRetrospective missingTaskRun = LessonRetrospectiveMother.proposed("TASK-MISSING").toBuilder()
                .taskRunId(999L)
                .build();
            assertThat(spiedService.saveRetrospective(missingTaskRun)).isEqualTo(missingTaskRun);

            taskRunMock.when(() -> TaskRunEntity.findByTaskRunId(42L)).thenReturn(taskRun);
            retroMock.when(() -> LessonRetrospectiveEntity.findByProjectAndTask("proj-1", "TASK-NEW"))
                .thenReturn(null);
            LessonRetrospective newRetro = LessonRetrospectiveMother.proposed("TASK-NEW").toBuilder()
                .taskRunId(42L)
                .triggerSource("T".repeat(200))
                .affectedPaths("P".repeat(600))
                .targetRuleSlug("S".repeat(300))
                .build();
            LessonRetrospective savedNew = spiedService.saveRetrospective(newRetro);
            assertThat(savedNew.triggerSource()).hasSize(128);
            assertThat(savedNew.affectedPaths()).hasSize(512);
            assertThat(savedNew.targetRuleSlug()).hasSize(255);

            retroMock.when(() -> LessonRetrospectiveEntity.findByProjectAndTask("proj-1", "TASK-9"))
                .thenReturn(existingEntity);
            LessonRetrospective updated = spiedService.saveRetrospective(
                LessonRetrospectiveMother.proposed("TASK-9").toBuilder().taskRunId(42L).build()
            );
            assertThat(updated.id()).isEqualTo(9L);

            MetricLog savedMetric = spiedService.saveMetricLog(MetricLog.builder()
                .taskRunId(42L)
                .phaseName("RETROSPECTIVE_POSTMORTEM")
                .cognitivePhase(CognitivePhase.RETROSPECTIVE)
                .modelName("architect-gate")
                .promptTokens(250)
                .completionTokens(75)
                .costUsd(new BigDecimal("0.001"))
                .cacheHit(false)
                .retrievedAdrs("ADR-017")
                .createdAt(Instant.parse("2026-12-15T10:00:00Z"))
                .build());
            assertThat(savedMetric.cognitivePhase()).isEqualTo(CognitivePhase.RETROSPECTIVE);
        }
    }
}
