package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.RetrospectivePersistenceService;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.testutil.LessonRetrospectiveMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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

        LessonRetrospective proposed = LessonRetrospectiveMother.proposed("TASK-LEARN-2");
        when(distillation.distill(any())).thenReturn(
            RetrospectiveDistillationService.DistillationOutcome.builder()
                .llmInvoked(true)
                .retrospective(proposed)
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

        // Resilience when persistence throws
        when(persistence.saveRetrospective(any())).thenThrow(new IllegalStateException("db down"));
        when(persistence.saveMetricLog(any())).thenThrow(new IllegalStateException("db down"));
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

        // Null persistence service and null taskRunId branches
        RetrospectiveLearningCoordinator noDbCoordinator = new RetrospectiveLearningCoordinator(distillation, null, uiPublisher);
        LessonRetrospective nullRunIdRetro = LessonRetrospectiveMother.cleanRun("T-NODB").toBuilder().taskRunId(null).build();
        when(distillation.distill(any()))
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(false).retrospective(nullRunIdRetro).build())
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(true).retrospective(proposed.toBuilder().taskRunId(null).build()).build());
        assertThat(noDbCoordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder().repoRoot(tempDir).projectId("p").taskId("T-NODB").build()
        ).taskRunId()).isNull();
        assertThat(coordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder().repoRoot(tempDir).projectId("p").taskId("T-NULLID").build()
        ).taskRunId()).isNull();

        when(distillation.distill(any()))
            .thenReturn(RetrospectiveDistillationService.DistillationOutcome.builder().llmInvoked(false).retrospective(null).build());
        assertThat(coordinator.recordAndDistill(
            RetrospectiveDistillationService.DistillationRequest.builder().repoRoot(tempDir).projectId("p").taskId("T-NULLRETRO").build()
        )).isNull();
    }
}
