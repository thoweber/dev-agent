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
import org.jspecify.annotations.Nullable;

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
    private final @Nullable Event<UiEvent> uiEvents;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public CognitiveCodeStepRunner(
        FullStackCodeSynthesizerAiService coderAiService,
        Event<UiEvent> uiEvents,
        SecretRedactionFilter secretFilter
    ) {
        this.coderAiService = coderAiService;
        this.uiEvents = uiEvents;
        this.secretFilter = secretFilter;
    }

    public CognitiveCodeStepRunner(
        FullStackCodeSynthesizerAiService coderAiService,
        Event<UiEvent> uiEvents
    ) {
        this(coderAiService, uiEvents, new SecretRedactionFilter());
    }

    public CognitiveCodeStepRunner(FullStackCodeSynthesizerAiService coderAiService) {
        this.coderAiService = coderAiService;
        this.uiEvents = null;
        this.secretFilter = new SecretRedactionFilter();
    }

    public void executeStep(TaskId taskId, String prompt, CognitiveContext context) {
        String phase = CognitivePhase.CODER.name();

        fireEvent(UiEvent.toolStarted(taskId, phase, "FullStackCodeSynthesizerAiService", "Synthesizing TDD step"));
        LlmTelemetryRecorder.startCapture();
        String output;
        Optional<LlmTelemetryRecorder.TokenTelemetry> telemetryOpt;
        try {
            output = coderAiService.executeImplementationStep(
                taskId.value(),
                ArchitectGatekeeper.sanitizeXmlPromptData(prompt, secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(context.rulesContext(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(context.formattedAdrs(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(context.frameworkGuidance(), secretFilter)
            );
            telemetryOpt = LlmTelemetryRecorder.consumeCapture();
        } finally {
            LlmTelemetryRecorder.clear();
        }

        if (telemetryOpt.isPresent()) {
            LlmTelemetryRecorder.TokenTelemetry telemetry = telemetryOpt.get();
            String coderModel = telemetry.modelName();
            if (coderModel.isBlank()) {
                coderModel = "coder";
            }
            fireEvent(UiEvent.cost(taskId, CognitivePhase.CODER, coderModel, telemetry.promptTokens(), telemetry.completionTokens()));
        }
        String safeOutput = Objects.requireNonNullElse(output, "");
        if (!safeOutput.isBlank()) {
            fireEvent(UiEvent.tokenDelta(taskId, phase, "coder", safeOutput));
        }
    }

    private void fireEvent(UiEvent event) {
        if (nonNull(uiEvents)) {
            uiEvents.fire(event);
        }
    }
}
