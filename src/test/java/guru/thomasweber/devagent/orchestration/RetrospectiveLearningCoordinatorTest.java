package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.RetrospectivePersistenceService;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.LessonRetrospectiveMother;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RetrospectiveLearningCoordinatorTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    private RetrospectiveDistillationService.DistillationRequest.DistillationRequestBuilder baseRequest(
        String taskId,
        DevAgentConfig.LearningConfig learningConfig
    ) {
        return RetrospectiveDistillationService.DistillationRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .projectId(ProjectId.fromCoordinate("proj-1"))
            .taskRunId(0L)
            .taskId(TaskId.of(taskId))
            .prNumber(0)
            .triggerSources(List.of())
            .remediationNotes(List.of())
            .config(learningConfig);
    }

    @Test
    @DisplayName("Given clean run outcome - when recordAndDistill called - then saves LessonRetrospective without logging RETROSPECTIVE MetricLog")
    void givenCleanRun_whenRecordAndDistill_thenSkipsRetrospectiveMetricLog() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();

        LessonRetrospective clean = LessonRetrospectiveMother.cleanRun("TASK-CLEAN-1");
        when(distillation.distill(any())).thenReturn(
            RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(false)
                .retrospective(clean)
                .build()
        );
        when(persistence.saveRetrospective(any())).thenAnswer(inv -> inv.getArgument(0));

        RetrospectiveLearningCoordinator coordinator = new RetrospectiveLearningCoordinator(
            distillation, persistence, uiEvents
        );
        DevAgentConfig config = configLoader.loadFromYaml("");

        LessonRetrospective saved = coordinator.recordAndDistill(
            baseRequest("TASK-CLEAN-1", config.learning())
                .taskRunId(1L)
                .firstCandidateSha(CommitSha.of("sha1"))
                .initialPrSha(CommitSha.of("sha1"))
                .finalCommitSha(CommitSha.of("sha1"))
                .internalReviewTurns(0)
                .remoteRemediationTurns(0)
                .build()
        );

        assertThat(saved.ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);
        verify(persistence).saveRetrospective(clean);
        verify(persistence, never()).saveMetricLog(any());
    }

    @Test
    @DisplayName("Given LLM post-mortem run - when recordAndDistill called - then saves LessonRetrospective and RETROSPECTIVE MetricLog")
    void givenPostMortemRun_whenRecordAndDistill_thenPersistsRetrospectiveAndMetricLog() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();

        LessonRetrospective proposed = LessonRetrospectiveMother.proposed("TASK-LEARN-2");
        when(distillation.distill(any())).thenReturn(
            RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(true)
                .retrospective(proposed)
                .modelName("claude-sonnet-4-6")
                .promptTokens(320)
                .completionTokens(95)
                .costUsd(new BigDecimal("0.0025"))
                .build()
        );
        when(persistence.saveRetrospective(any())).thenAnswer(inv -> inv.getArgument(0));
        when(persistence.saveMetricLog(any())).thenAnswer(inv -> inv.getArgument(0));

        RetrospectiveLearningCoordinator coordinator = new RetrospectiveLearningCoordinator(
            distillation, persistence, uiEvents
        );
        DevAgentConfig config = configLoader.loadFromYaml("");

        coordinator.recordAndDistill(
            baseRequest("TASK-LEARN-2", config.learning())
                .taskRunId(1L)
                .firstCandidateSha(CommitSha.of("sha1"))
                .initialPrSha(CommitSha.of("sha1"))
                .finalCommitSha(CommitSha.of("sha2"))
                .internalReviewTurns(1)
                .remoteRemediationTurns(0)
                .triggerSources(List.of("ARCHITECT_GATE"))
                .build()
        );

        ArgumentCaptor<MetricLog> metricCaptor = ArgumentCaptor.forClass(MetricLog.class);
        verify(persistence).saveMetricLog(metricCaptor.capture());
        assertThat(metricCaptor.getValue().cognitivePhase()).isEqualTo(CognitivePhase.RETROSPECTIVE);
        assertThat(metricCaptor.getValue().taskRunId()).isEqualTo(1L);
        assertThat(metricCaptor.getValue().modelName()).isEqualTo("claude-sonnet-4-6");
        assertThat(metricCaptor.getValue().promptTokens()).isEqualTo(320);
        assertThat(metricCaptor.getValue().completionTokens()).isEqualTo(95);
        assertThat(metricCaptor.getValue().costUsd()).isEqualByComparingTo("0.0025");
        assertThat(uiEvents.events())
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .singleElement()
            .satisfies(cost -> {
                assertThat(cost.modelName()).isEqualTo("claude-sonnet-4-6");
                assertThat(cost.promptTokens()).isEqualTo(320);
                assertThat(cost.completionTokens()).isEqualTo(95);
                assertThat(cost.modelCost().usd()).isEqualByComparingTo("0.0025");
            });
    }

    @Test
    @DisplayName("Given persistence throws - when recordAndDistill called - then returns fallback LessonRetrospective")
    void givenPersistenceThrows_whenRecordAndDistill_thenReturnsFallbackRetrospective() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();

        LessonRetrospective proposed = LessonRetrospectiveMother.proposed("TASK-LEARN-ERR");
        when(distillation.distill(any())).thenReturn(
            RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(true)
                .retrospective(proposed)
                .build()
        );
        when(persistence.saveRetrospective(any())).thenThrow(new IllegalStateException("db down"));
        when(persistence.saveMetricLog(any())).thenThrow(new IllegalStateException("db down"));

        RetrospectiveLearningCoordinator coordinator = new RetrospectiveLearningCoordinator(
            distillation, persistence, uiEvents
        );
        DevAgentConfig config = configLoader.loadFromYaml("");

        LessonRetrospective fallbackResult = coordinator.recordAndDistill(
            baseRequest("TASK-LEARN-ERR", config.learning())
                .taskRunId(1L)
                .firstCandidateSha(CommitSha.of("sha1"))
                .initialPrSha(CommitSha.of("sha1"))
                .finalCommitSha(CommitSha.of("sha2"))
                .internalReviewTurns(1)
                .build()
        );
        assertThat(fallbackResult).isNotNull();
    }

    @Test
    @DisplayName("Given null persistence or null taskRunId - when recordAndDistill called - then completes without error")
    void givenNullPersistenceOrTaskRunId_whenRecordAndDistill_thenCompletesWithoutError() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        when(persistence.saveRetrospective(any())).thenAnswer(inv -> inv.getArgument(0));

        LessonRetrospective proposed = LessonRetrospectiveMother.proposed("T-NULLID").toBuilder().taskRunId(0L).build();
        LessonRetrospective nullRunIdRetro = LessonRetrospectiveMother.cleanRun("T-NODB").toBuilder().taskRunId(0L).build();
        when(distillation.distill(any()))
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(false).retrospective(nullRunIdRetro).build())
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(true).retrospective(proposed).build());

        DevAgentConfig.LearningConfig learningConfig = configLoader.loadFromYaml("").learning();
        RetrospectiveLearningCoordinator noDbCoordinator = new RetrospectiveLearningCoordinator(distillation, uiEvents);
        assertThat(noDbCoordinator.recordAndDistill(baseRequest("T-NODB", learningConfig).build()).taskRunId()).isZero();

        RetrospectiveLearningCoordinator dbCoordinator = new RetrospectiveLearningCoordinator(distillation, persistence, uiEvents);
        assertThat(dbCoordinator.recordAndDistill(baseRequest("T-NULLID", learningConfig).build()).taskRunId()).isZero();
    }

    @Test
    @DisplayName("Given default retrospective in outcome - when recordAndDistill called - then returns normalized default")
    void givenDefaultRetrospectiveOutcome_whenRecordAndDistill_thenReturnsDefault() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        when(distillation.distill(any()))
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(false).build());

        RetrospectiveLearningCoordinator coordinator = new RetrospectiveLearningCoordinator(
            distillation, persistence, uiEvents
        );
        assertThat(coordinator.recordAndDistill(
            baseRequest("T-NULLRETRO", configLoader.loadFromYaml("").learning()).build()
        ).taskRunId()).isZero();
    }

    @Test
    @DisplayName("Given blank or null modelName and null costUsd in LLM outcome - when recordAndDistill called - then applies defaults")
    void givenBlankModelAndNullCost_whenRecordAndDistill_thenAppliesDefaults() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        LessonRetrospective proposed = LessonRetrospectiveMother.proposed("TASK-DEFAULT-META");
        when(persistence.saveRetrospective(any())).thenAnswer(inv -> inv.getArgument(0));
        when(persistence.saveMetricLog(any())).thenAnswer(inv -> inv.getArgument(0));
        when(distillation.distill(any()))
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(true)
                .retrospective(proposed)
                .modelName("   ")
                .build())
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(true)
                .retrospective(proposed)
                .build());

        RetrospectiveLearningCoordinator coordinator = new RetrospectiveLearningCoordinator(
            distillation, persistence, uiEvents
        );
        RetrospectiveLearningCoordinator noDbCoordinator = new RetrospectiveLearningCoordinator(
            distillation, uiEvents
        );
        RetrospectiveDistillationService.DistillationRequest req =
            baseRequest("TASK-DEFAULT-META", configLoader.loadFromYaml("").learning()).build();

        coordinator.recordAndDistill(req);
        coordinator.recordAndDistill(req);
        assertThat(noDbCoordinator.recordAndDistill(req).taskId()).isEqualTo(TaskId.of("TASK-DEFAULT-META"));

        ArgumentCaptor<MetricLog> metricCaptor = ArgumentCaptor.forClass(MetricLog.class);
        verify(persistence, times(2)).saveMetricLog(metricCaptor.capture());
        assertThat(metricCaptor.getAllValues())
            .allSatisfy(metric -> {
                assertThat(metric.modelName()).isEqualTo("architect-gate");
                assertThat(metric.costUsd()).isEqualByComparingTo("0");
            });
    }
}
