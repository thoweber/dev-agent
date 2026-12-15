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

import java.util.Objects;

import static java.util.Objects.nonNull;

/**
 * Cohesive planning service drafting phased implementation plans via {@link FullStackPlannerAiService},
 * serializing plan payloads with CDI {@link ObjectMapper}, and emitting planner {@link UiEvent} telemetry (ADR-015, ADR-016).
 */
@ApplicationScoped
@RegisterForReflection
public class CognitivePlanner {

    private final FullStackPlannerAiService plannerAiService;
    private final ObjectMapper objectMapper;
    private final Event<UiEvent> uiEvents;
    private final SecretRedactionFilter secretFilter = new SecretRedactionFilter();

    @Inject
    public CognitivePlanner(
        FullStackPlannerAiService plannerAiService,
        ObjectMapper objectMapper,
        Event<UiEvent> uiEvents
    ) {
        this.plannerAiService = plannerAiService;
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.uiEvents = uiEvents;
    }

    @RegisterForReflection
    public record PlanDraftResult(
        ImplementationPlan plan,
        String approvedPlanJson
    ) {
    }

    public PlanDraftResult draftAndSerialize(TaskId taskId, String instruction, CognitiveContext context) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        ImplementationPlan plan = draftPlan(taskId.value(), instruction, context);
        return new PlanDraftResult(plan, serializePlan(plan));
    }

    public ImplementationPlan draftPlan(String taskId, String instruction, CognitiveContext context) {
        CognitiveContext effectiveContext = Objects.requireNonNullElseGet(context, CognitiveContext::empty);
        String phase = CognitivePhase.PLANNING.name();
        fireEvent(UiEvent.info(taskId, phase, "Generating phased implementation plan"));
        fireEvent(UiEvent.toolStarted(taskId, phase, "FullStackPlannerAiService", "Draft implementation DAG"));

        LlmTelemetryRecorder.startCapture();
        ImplementationPlan plan;
        LlmTelemetryRecorder.TokenTelemetry telemetry;
        try {
            plan = plannerAiService.draftPlan(
                ArchitectGatekeeper.sanitizeXmlPromptData(Objects.requireNonNullElse(instruction, ""), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(effectiveContext.rulesContext(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(effectiveContext.formattedAdrs(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(effectiveContext.frameworkGuidance(), secretFilter)
            );
            telemetry = LlmTelemetryRecorder.consumeCapture();
        } finally {
            LlmTelemetryRecorder.clear();
        }

        emitCostEvent(taskId, phase, telemetry);
        return Objects.requireNonNullElseGet(plan, () -> ImplementationPlan.builder().summary(instruction).build());
    }

    private void emitCostEvent(String taskId, String phase, LlmTelemetryRecorder.TokenTelemetry telemetry) {
        String modelName = "planner";
        int promptTokens = 0;
        int completionTokens = 0;
        if (nonNull(telemetry)) {
            if (nonNull(telemetry.modelName()) && !telemetry.modelName().isBlank()) {
                modelName = telemetry.modelName();
            }
            promptTokens = telemetry.promptTokens();
            completionTokens = telemetry.completionTokens();
        }
        fireEvent(UiEvent.cost(taskId, phase, modelName, promptTokens, completionTokens));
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
