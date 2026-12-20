package guru.thomasweber.devagent.cognitive;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static java.util.Objects.nonNull;

/**
 * Cohesive planning service drafting phased implementation plans via {@link FullStackPlannerAiService},
 * serializing plan payloads with CDI {@link ObjectMapper}, and emitting planner {@link UiEvent} telemetry (ADR-015, ADR-016).
 */
@ApplicationScoped
@RegisterForReflection
public class CognitivePlanner {

    private static final String DEFAULT_MODEL_NAME = "planner";

    private final FullStackPlannerAiService plannerAiService;
    private final ObjectMapper objectMapper;
    private final @Nullable Event<UiEvent> uiEvents;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public CognitivePlanner(
        FullStackPlannerAiService plannerAiService,
        ObjectMapper objectMapper,
        Event<UiEvent> uiEvents,
        SecretRedactionFilter secretFilter
    ) {
        this.plannerAiService = plannerAiService;
        this.objectMapper = objectMapper;
        this.uiEvents = uiEvents;
        this.secretFilter = secretFilter;
    }

    public CognitivePlanner(
        FullStackPlannerAiService plannerAiService,
        ObjectMapper objectMapper,
        Event<UiEvent> uiEvents
    ) {
        this(plannerAiService, objectMapper, uiEvents, new SecretRedactionFilter());
    }

    public CognitivePlanner(FullStackPlannerAiService plannerAiService, ObjectMapper objectMapper) {
        this.plannerAiService = plannerAiService;
        this.objectMapper = objectMapper;
        this.uiEvents = null;
        this.secretFilter = new SecretRedactionFilter();
    }

    @RegisterForReflection
    public record PlanDraftResult(
        ImplementationPlan plan,
        String approvedPlanJson
    ) {
    }

    public PlanDraftResult draftAndSerialize(TaskId taskId, String instruction, CognitiveContext context) {
        ImplementationPlan plan = draftPlan(taskId, instruction, context);
        return new PlanDraftResult(plan, serializePlan(plan));
    }

    public ImplementationPlan draftPlan(TaskId taskId, String instruction, CognitiveContext context) {
        String phase = CognitivePhase.PLANNING.name();
        fireEvent(UiEvent.info(taskId, phase, "Generating phased implementation plan"));
        fireEvent(UiEvent.toolStarted(taskId, phase, "FullStackPlannerAiService", "Draft implementation DAG"));

        Consumer<UiEvent> sink = nonNull(uiEvents) ? uiEvents::fire : _ -> {};
        AtomicBoolean failed = new AtomicBoolean(false);
        ImplementationPlan plan = LlmTelemetryRecorder.captureAround(
            telemetryOpt -> {
                if (telemetryOpt.isPresent()) {
                    LlmTelemetryRecorder.emitCostEvent(taskId, CognitivePhase.PLANNING, DEFAULT_MODEL_NAME, telemetryOpt.get(), sink);
                } else if (!failed.get()) {
                    LlmTelemetryRecorder.emitCostEvent(
                        taskId, CognitivePhase.PLANNING, DEFAULT_MODEL_NAME, new LlmTelemetryRecorder.TokenTelemetry(DEFAULT_MODEL_NAME, 0, 0), sink
                    );
                }
            },
            () -> {
                try {
                    return plannerAiService.draftPlan(
                        ArchitectGatekeeper.sanitizeXmlPromptData(instruction, secretFilter),
                        ArchitectGatekeeper.sanitizeXmlPromptData(context.rulesContext(), secretFilter),
                        ArchitectGatekeeper.sanitizeXmlPromptData(context.formattedAdrs(), secretFilter),
                        ArchitectGatekeeper.sanitizeXmlPromptData(context.frameworkGuidance(), secretFilter)
                    );
                } catch (RuntimeException ex) {
                    failed.set(true);
                    throw ex;
                }
            }
        );
        return Objects.requireNonNullElseGet(plan, () -> ImplementationPlan.builder().summary(instruction).build());
    }

    private String serializePlan(ImplementationPlan plan) {
        try {
            return objectMapper.writeValueAsString(plan);
        } catch (JsonProcessingException _) {
            return "{}";
        }
    }

    private void fireEvent(UiEvent event) {
        if (nonNull(uiEvents)) {
            uiEvents.fire(event);
        }
    }
}
