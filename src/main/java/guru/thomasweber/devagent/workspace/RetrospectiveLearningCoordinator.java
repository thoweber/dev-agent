package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.entity.RetrospectivePersistenceService;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiagnosticLevel;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

import static java.util.Objects.nonNull;

/**
 * Coordinates post-execution retrospective distillation with H2 persistence and {@code RETROSPECTIVE} phase telemetry (ADR-012, ADR-017).
 */
@ApplicationScoped
@RegisterForReflection
public class RetrospectiveLearningCoordinator {

    private final RetrospectiveDistillationService distillationService;
    private final RetrospectivePersistenceService persistenceService;
    private final UiEventPublisher uiEventPublisher;

    @Inject
    public RetrospectiveLearningCoordinator(
        RetrospectiveDistillationService distillationService,
        RetrospectivePersistenceService persistenceService,
        UiEventPublisher uiEventPublisher
    ) {
        this.distillationService = distillationService;
        this.persistenceService = persistenceService;
        this.uiEventPublisher = Objects.requireNonNullElseGet(uiEventPublisher, UiEventPublisher::new);
    }

    public LessonRetrospective recordAndDistill(RetrospectiveDistillationService.DistillationRequest request) {
        RetrospectiveDistillationService.DistillationOutcome outcome = distillationService.distill(request);
        LessonRetrospective retro = outcome.retrospective();
        if (nonNull(persistenceService) && nonNull(retro) && nonNull(retro.taskRunId())) {
            try {
                retro = persistenceService.saveRetrospective(retro);
            } catch (RuntimeException _) {
                // Non-blocking fallback when persistence runtime is unavailable
            }
        }
        if (outcome.llmInvoked()) {
            Instant now = Instant.now();
            if (nonNull(persistenceService) && nonNull(retro) && nonNull(retro.taskRunId())) {
                try {
                    persistenceService.saveMetricLog(MetricLog.builder()
                        .taskRunId(retro.taskRunId())
                        .phaseName("RETROSPECTIVE_POSTMORTEM")
                        .cognitivePhase(CognitivePhase.RETROSPECTIVE)
                        .modelName("architect-gate")
                        .promptTokens(0)
                        .completionTokens(0)
                        .costUsd(BigDecimal.ZERO)
                        .cacheHit(false)
                        .retrievedAdrs("ADR-017")
                        .createdAt(now)
                        .build());
                } catch (RuntimeException _) {
                    // Non-blocking fallback
                }
            }
            uiEventPublisher.publish(CostUpdatedEvent.builder()
                .taskId(request.taskId())
                .cognitivePhase(CognitivePhase.RETROSPECTIVE.name())
                .modelName("architect-gate")
                .promptTokens(0)
                .completionTokens(0)
                .costUsd(BigDecimal.ZERO)
                .cacheHit(false)
                .timestamp(now)
                .build());
            uiEventPublisher.publish(DiagnosticEvent.builder()
                .taskId(request.taskId())
                .phase(CognitivePhase.RETROSPECTIVE.name())
                .level(DiagnosticLevel.INFO)
                .message("Retrospective completed with outcome " + retro.ruleOutcome())
                .timestamp(now)
                .build());
        } else {
            uiEventPublisher.publish(DiagnosticEvent.builder()
                .taskId(request.taskId())
                .phase(CognitivePhase.RETROSPECTIVE.name())
                .level(DiagnosticLevel.INFO)
                .message("Clean run fast skip: conductPostMortem skipped at $0.00")
                .timestamp(Instant.now())
                .build());
        }
        return retro;
    }
}
