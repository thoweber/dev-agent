package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.RetrospectivePersistenceService;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.LessonRetrospectiveMother;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.UiEventPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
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

    @Test
    @DisplayName("Given clean run outcome - when recordAndDistill called - then saves LessonRetrospective without logging RETROSPECTIVE MetricLog")
    void givenCleanRun_whenRecordAndDistill_thenSkipsRetrospectiveMetricLog() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());

        LessonRetrospective clean = LessonRetrospectiveMother.cleanRun("TASK-CLEAN-1");
        when(distillation.distill(any())).thenReturn(
            RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(false)
                .retrospective(clean)
                .build()
        );
        when(persistence.saveRetrospective(any())).thenAnswer(inv -> inv.getArgument(0));

        RetrospectiveLearningCoordinator coordinator = new RetrospectiveLearningCoordinator(
            distillation, persistence, uiPublisher
        );
        DevAgentConfig config = configLoader.loadFromYaml("");

        LessonRetrospective saved = coordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(tempDir)
                .worktreePath(tempDir)
                .projectId("proj-1")
                .taskRunId(1L)
                .taskId("TASK-CLEAN-1")
                .firstCandidateSha("sha1")
                .initialPrSha("sha1")
                .finalCommitSha("sha1")
                .internalReviewTurns(0)
                .remoteRemediationTurns(0)
                .config(config.learning())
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
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());
        List<UiEvent> capturedEvents = new ArrayList<>();
        uiPublisher.registerSink(capturedEvents::add);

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
            distillation, persistence, uiPublisher
        );
        DevAgentConfig config = configLoader.loadFromYaml("");

        coordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(tempDir)
                .worktreePath(tempDir)
                .projectId("proj-1")
                .taskRunId(1L)
                .taskId("TASK-LEARN-2")
                .firstCandidateSha("sha1")
                .initialPrSha("sha1")
                .finalCommitSha("sha2")
                .internalReviewTurns(1)
                .remoteRemediationTurns(0)
                .triggerSources(List.of("ARCHITECT_GATE"))
                .config(config.learning())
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
        assertThat(capturedEvents)
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .singleElement()
            .satisfies(cost -> {
                assertThat(cost.modelName()).isEqualTo("claude-sonnet-4-6");
                assertThat(cost.promptTokens()).isEqualTo(320);
                assertThat(cost.completionTokens()).isEqualTo(95);
                assertThat(cost.costUsd()).isEqualByComparingTo("0.0025");
            });
    }

    @Test
    @DisplayName("Given persistence throws - when recordAndDistill called - then returns fallback LessonRetrospective")
    void givenPersistenceThrows_whenRecordAndDistill_thenReturnsFallbackRetrospective() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());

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
            distillation, persistence, uiPublisher
        );
        DevAgentConfig config = configLoader.loadFromYaml("");

        LessonRetrospective fallbackResult = coordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(tempDir)
                .worktreePath(tempDir)
                .projectId("proj-1")
                .taskRunId(1L)
                .taskId("TASK-LEARN-ERR")
                .firstCandidateSha("sha1")
                .initialPrSha("sha1")
                .finalCommitSha("sha2")
                .internalReviewTurns(1)
                .config(config.learning())
                .build()
        );
        assertThat(fallbackResult).isNotNull();
    }

    @Test
    @DisplayName("Given null persistence or null taskRunId - when recordAndDistill called - then completes without error")
    void givenNullPersistenceOrTaskRunId_whenRecordAndDistill_thenCompletesWithoutError() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());
        when(persistence.saveRetrospective(any())).thenAnswer(inv -> inv.getArgument(0));

        LessonRetrospective proposed = LessonRetrospectiveMother.proposed("T-NULLID").toBuilder().taskRunId(null).build();
        LessonRetrospective nullRunIdRetro = LessonRetrospectiveMother.cleanRun("T-NODB").toBuilder().taskRunId(null).build();
        when(distillation.distill(any()))
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(false).retrospective(nullRunIdRetro).build())
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(true).retrospective(proposed).build());

        RetrospectiveLearningCoordinator noDbCoordinator = new RetrospectiveLearningCoordinator(distillation, null, uiPublisher);
        assertThat(noDbCoordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder().repoRoot(tempDir).projectId("p").taskId("T-NODB").build()
        ).taskRunId()).isNull();

        RetrospectiveLearningCoordinator dbCoordinator = new RetrospectiveLearningCoordinator(distillation, persistence, uiPublisher);
        assertThat(dbCoordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder().repoRoot(tempDir).projectId("p").taskId("T-NULLID").build()
        ).taskRunId()).isNull();
    }

    @Test
    @DisplayName("Given null retrospective in outcome - when recordAndDistill called - then returns null")
    void givenNullRetrospectiveOutcome_whenRecordAndDistill_thenReturnsNull() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());
        when(distillation.distill(any()))
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(false).retrospective(null).build());

        RetrospectiveLearningCoordinator coordinator = new RetrospectiveLearningCoordinator(
            distillation, persistence, uiPublisher
        );
        assertThat(coordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder().repoRoot(tempDir).projectId("p").taskId("T-NULLRETRO").build()
        )).isNull();
    }

    @Test
    @DisplayName("Given blank or null modelName and null costUsd in LLM outcome - when recordAndDistill called - then applies defaults")
    void givenBlankModelAndNullCost_whenRecordAndDistill_thenAppliesDefaults() {
        RetrospectiveDistillationService distillation = mock(RetrospectiveDistillationService.class);
        RetrospectivePersistenceService persistence = mock(RetrospectivePersistenceService.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());
        LessonRetrospective proposed = LessonRetrospectiveMother.proposed("TASK-DEFAULT-META");
        when(persistence.saveRetrospective(any())).thenAnswer(inv -> inv.getArgument(0));
        when(persistence.saveMetricLog(any())).thenAnswer(inv -> inv.getArgument(0));
        when(distillation.distill(any()))
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(true)
                .retrospective(proposed)
                .modelName("   ")
                .costUsd(null)
                .build())
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(true)
                .retrospective(proposed)
                .modelName(null)
                .costUsd(null)
                .build());

        RetrospectiveLearningCoordinator coordinator = new RetrospectiveLearningCoordinator(
            distillation, persistence, uiPublisher
        );
        RetrospectiveLearningCoordinator noDbCoordinator = new RetrospectiveLearningCoordinator(
            distillation, null, uiPublisher
        );
        RetrospectiveDistillationService.DistillationRequest req = RetrospectiveDistillationService.DistillationRequest.builder()
            .repoRoot(tempDir)
            .projectId("proj-1")
            .taskId("TASK-DEFAULT-META")
            .build();

        coordinator.recordAndDistill(req);
        coordinator.recordAndDistill(req);
        assertThat(noDbCoordinator.recordAndDistill(req).taskId()).isEqualTo("TASK-DEFAULT-META");

        ArgumentCaptor<MetricLog> metricCaptor = ArgumentCaptor.forClass(MetricLog.class);
        verify(persistence, times(2)).saveMetricLog(metricCaptor.capture());
        assertThat(metricCaptor.getAllValues())
            .allSatisfy(metric -> {
                assertThat(metric.modelName()).isEqualTo("architect-gate");
                assertThat(metric.costUsd()).isEqualByComparingTo("0");
            });
    }
}
