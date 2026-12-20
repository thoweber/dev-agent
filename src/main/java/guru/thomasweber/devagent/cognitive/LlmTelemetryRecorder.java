package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.ModelCostEstimator;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import jakarta.enterprise.event.Event;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Thread-scoped recorder capturing actual {@link ChatResponse} model names and {@link TokenUsage}
 * across LangChain4j {@link ChatModel} invocations for accurate cost/token telemetry (ADR-016, ADR-017).
 */
public final class LlmTelemetryRecorder {

    private static final ThreadLocal<TokenTelemetry> CURRENT = new ThreadLocal<>();

    private LlmTelemetryRecorder() {
    }

    public record TokenTelemetry(String modelName, int promptTokens, int completionTokens) {
    }

    public static void startCapture() {
        CURRENT.remove();
    }

    public static void capture(ChatResponse response) {
        Objects.requireNonNull(response, "response must not be null");
        String modelName = Objects.requireNonNullElse(response.modelName(), "");
        int inputTokens = 0;
        int outputTokens = 0;
        TokenUsage usage = response.tokenUsage();
        if (nonNull(usage)) {
            if (nonNull(usage.inputTokenCount())) {
                inputTokens = usage.inputTokenCount();
            }
            if (nonNull(usage.outputTokenCount())) {
                outputTokens = usage.outputTokenCount();
            }
        }
        TokenTelemetry existing = CURRENT.get();
        if (isNull(existing)) {
            CURRENT.set(new TokenTelemetry(modelName, inputTokens, outputTokens));
            return;
        }
        String mergedModel = existing.modelName();
        if (!modelName.isBlank()) {
            mergedModel = modelName;
        }
        CURRENT.set(new TokenTelemetry(
            mergedModel,
            existing.promptTokens() + inputTokens,
            existing.completionTokens() + outputTokens
        ));
    }

    public static Optional<TokenTelemetry> consumeCapture() {
        TokenTelemetry captured = CURRENT.get();
        CURRENT.remove();
        return Optional.ofNullable(captured);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static <T> T runWithCostTelemetry(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        Consumer<UiEvent> uiEventSink,
        Supplier<T> action
    ) {
        startCapture();
        T result;
        Throwable actionFailure = null;
        try {
            result = action.get();
        } catch (Throwable ex) {
            actionFailure = ex;
            throw ex;
        } finally {
            Optional<TokenTelemetry> telemetryOpt = consumeCapture();
            if (telemetryOpt.isPresent()) {
                emitCostEventSafely(taskId, phase, defaultModel, telemetryOpt.get(), uiEventSink, actionFailure);
            }
        }
        return result;
    }

    static void emitCostEventSafely(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        TokenTelemetry telemetry,
        Consumer<UiEvent> uiEventSink,
        @Nullable Throwable actionFailure
    ) {
        try {
            emitCostEvent(taskId, phase, defaultModel, telemetry, uiEventSink);
        } catch (RuntimeException emissionEx) {
            if (nonNull(actionFailure)) {
                actionFailure.addSuppressed(emissionEx);
            } else {
                throw emissionEx;
            }
        }
    }

    public static <T> T runWithCostTelemetry(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        @Nullable Event<UiEvent> uiEvents,
        Supplier<T> action
    ) {
        Consumer<UiEvent> sink = nonNull(uiEvents) ? uiEvents::fire : _ -> {};
        return runWithCostTelemetry(taskId, phase, defaultModel, sink, action);
    }

    public static void emitCostEvent(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        TokenTelemetry telemetry,
        Event<UiEvent> uiEvents
    ) {
        emitCostEvent(taskId, phase, defaultModel, telemetry, uiEvents::fire);
    }

    public static void emitCostEvent(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        TokenTelemetry telemetry,
        Consumer<UiEvent> uiEventSink
    ) {
        String modelName = telemetry.modelName().isBlank() ? defaultModel : telemetry.modelName();
        BigDecimal costUsd = ModelCostEstimator.estimateUsd(modelName, telemetry.promptTokens(), telemetry.completionTokens());
        uiEventSink.accept(UiEvent.cost(
            taskId, phase, modelName, telemetry.promptTokens(), telemetry.completionTokens(), costUsd, false
        ));
    }

    static ChatModel wrap(ChatModel delegate) {
        Objects.requireNonNull(delegate, "delegate must not be null");
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                ChatResponse response = delegate.chat(request);
                capture(response);
                return response;
            }
        };
    }
}
