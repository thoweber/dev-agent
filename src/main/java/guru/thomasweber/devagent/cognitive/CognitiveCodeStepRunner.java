package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;

import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.nonNull;

/**
 * Invokes {@link FullStackCodeSynthesizerAiService} with XML-sanitized context payloads,
 * captures {@link LlmTelemetryRecorder} token metrics, and emits typed coder {@link UiEvent}s (ADR-015, ADR-016).
 */
@ApplicationScoped
@RegisterForReflection
public class CognitiveCodeStepRunner {

    private final FullStackCodeSynthesizerAiService coderAiService;
    private final Event<UiEvent> uiEvents;
    private final SecretRedactionFilter secretFilter = new SecretRedactionFilter();

    @Inject
    public CognitiveCodeStepRunner(
        FullStackCodeSynthesizerAiService coderAiService,
        Event<UiEvent> uiEvents
    ) {
        this.coderAiService = coderAiService;
        this.uiEvents = uiEvents;
    }

    public void executeStep(TaskId taskId, String prompt, CognitiveContext context) {
        Objects.requireNonNull(taskId, "taskId must not be null");
        CognitiveContext effectiveContext = Objects.requireNonNullElseGet(context, CognitiveContext::empty);
        String phase = CognitivePhase.CODER.name();
        String taskIdValue = taskId.value();

        fireEvent(UiEvent.toolStarted(taskIdValue, phase, "FullStackCodeSynthesizerAiService", "Synthesizing TDD step"));
        LlmTelemetryRecorder.startCapture();
        String output;
        Optional<LlmTelemetryRecorder.TokenTelemetry> telemetryOpt;
        try {
            output = coderAiService.executeImplementationStep(
                taskIdValue,
                ArchitectGatekeeper.sanitizeXmlPromptData(prompt, secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(effectiveContext.rulesContext(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(effectiveContext.formattedAdrs(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(effectiveContext.frameworkGuidance(), secretFilter)
            );
            telemetryOpt = LlmTelemetryRecorder.consumeCapture();
        } finally {
            LlmTelemetryRecorder.clear();
        }

        if (telemetryOpt.isPresent()) {
            LlmTelemetryRecorder.TokenTelemetry telemetry = telemetryOpt.get();
            String defaultCoder = "coder";
            String coderModel = Objects.requireNonNullElse(telemetry.modelName(), defaultCoder);
            if (coderModel.isBlank()) {
                coderModel = defaultCoder;
            }
            fireEvent(UiEvent.cost(taskIdValue, phase, coderModel, telemetry.promptTokens(), telemetry.completionTokens()));
        }
        String safeOutput = Objects.requireNonNullElse(output, "");
        if (!safeOutput.isBlank()) {
            fireEvent(UiEvent.tokenDelta(taskIdValue, phase, "coder", safeOutput));
        }
    }

    private void fireEvent(UiEvent event) {
        if (nonNull(uiEvents)) {
            uiEvents.fire(event);
        }
    }
}
