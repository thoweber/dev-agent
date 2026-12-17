package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.entity.RetrospectivePersistenceService;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.MetricLog;
import guru.thomasweber.devagent.model.UiEvent;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Instant;

import static java.util.Objects.nonNull;

/**
 * Coordinates post-execution retrospective distillation with H2 persistence and {@code RETROSPECTIVE} phase telemetry (ADR-012, ADR-017).
 */
@ApplicationScoped
@RegisterForReflection
public class RetrospectiveLearningCoordinator {

    private final RetrospectiveDistillationService distillationService;
    private final @Nullable RetrospectivePersistenceService persistenceService;
    private final @Nullable Event<UiEvent> uiEvents;

    @Inject
    public RetrospectiveLearningCoordinator(
        RetrospectiveDistillationService distillationService,
        RetrospectivePersistenceService persistenceService,
        Event<UiEvent> uiEvents
    ) {
        this.distillationService = distillationService;
        this.persistenceService = persistenceService;
        this.uiEvents = uiEvents;
    }

    public RetrospectiveLearningCoordinator(
        RetrospectiveDistillationService distillationService,
        Event<UiEvent> uiEvents
    ) {
        this.distillationService = distillationService;
        this.persistenceService = null;
        this.uiEvents = uiEvents;
    }

    public LessonRetrospective recordAndDistill(RetrospectiveDistillationService.DistillationRequest request) {
        RetrospectiveDistillationService.DistillationOutcome outcome = distillationService.distill(request);
        LessonRetrospective retro = outcome.retrospective();
        if (nonNull(persistenceService) && retro.taskRunId() > 0) {
            try {
                retro = persistenceService.saveRetrospective(retro);
            } catch (RuntimeException _) {
                // Non-blocking fallback when persistence runtime is unavailable
            }
        }
        if (outcome.llmInvoked()) {
            Instant now = Instant.now();
            String modelName = outcome.modelName();
            int promptTokens = outcome.promptTokens();
            int completionTokens = outcome.completionTokens();
            BigDecimal costUsd = outcome.costUsd();
            if (nonNull(persistenceService) && retro.taskRunId() > 0) {
                try {
                    persistenceService.saveMetricLog(MetricLog.builder()
                        .taskRunId(retro.taskRunId())
                        .phaseName("RETROSPECTIVE_POSTMORTEM")
                        .cognitivePhase(CognitivePhase.RETROSPECTIVE)
                        .modelName(modelName)
                        .promptTokens(promptTokens)
                        .completionTokens(completionTokens)
                        .costUsd(costUsd)
                        .cacheHit(false)
                        .retrievedAdrs("ADR-017")
                        .createdAt(now)
                        .build());
                } catch (RuntimeException _) {
                    // Non-blocking fallback
                }
            }
            fireEvent(UiEvent.cost(
                request.taskId().value(),
                CognitivePhase.RETROSPECTIVE.name(),
                modelName,
                promptTokens,
                completionTokens,
                costUsd,
                false
            ));
            fireEvent(UiEvent.info(
                request.taskId().value(),
                CognitivePhase.RETROSPECTIVE.name(),
                "Retrospective completed with outcome " + retro.ruleOutcome()
            ));
        } else {
            fireEvent(UiEvent.info(
                request.taskId().value(),
                CognitivePhase.RETROSPECTIVE.name(),
                "Clean run fast skip: conductPostMortem skipped at $0.00"
            ));
        }
        return retro;
    }

    private void fireEvent(UiEvent event) {
        if (nonNull(uiEvents)) {
            uiEvents.fire(event);
        }
    }
}
