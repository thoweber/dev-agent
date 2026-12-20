package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import guru.thomasweber.devagent.model.BudgetExceededException;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.ModelCostEstimator;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import jakarta.enterprise.event.Event;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;
import static java.util.Objects.requireNonNullElse;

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
        String modelName = requireNonNullElse(response.modelName(), "");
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

    public static <T> T captureAround(Consumer<Optional<TokenTelemetry>> onComplete, Supplier<T> action) {
        startCapture();
        T result;
        Optional<TokenTelemetry> telemetryOpt;
        try {
            result = action.get();
            telemetryOpt = consumeCapture();
        } catch (RuntimeException actionFailure) {
            Optional<TokenTelemetry> capturedOnFailure = consumeCapture();
            try {
                onComplete.accept(capturedOnFailure);
            } catch (BudgetExceededException budgetEx) {
                budgetEx.addSuppressed(actionFailure);
                throw budgetEx;
            } catch (RuntimeException callbackEx) {
                actionFailure.addSuppressed(callbackEx);
            }
            throw actionFailure;
        } finally {
            clear();
        }
        onComplete.accept(telemetryOpt);
        return result;
    }

    public static <T> T runWithCostTelemetry(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        Consumer<UiEvent> uiEventSink,
        Supplier<T> action
    ) {
        return captureAround(
            telemetryOpt -> telemetryOpt.ifPresent(
                telemetry -> emitCostEvent(taskId, phase, defaultModel, telemetry, uiEventSink)
            ),
            action
        );
    }

    public static <T> T runWithCostTelemetry(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        Event<UiEvent> uiEvents,
        Supplier<T> action
    ) {
        return runWithCostTelemetry(taskId, phase, defaultModel, uiEvents::fire, action);
    }

    public static <T> T runWithCostTelemetryOrCacheHit(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        Event<UiEvent> uiEvents,
        Supplier<T> action
    ) {
        return runWithCostTelemetryOrCacheHit(taskId, phase, defaultModel, uiEvents::fire, action);
    }

    public static <T> T runWithCostTelemetryOrCacheHit(
        TaskId taskId,
        CognitivePhase phase,
        String defaultModel,
        Consumer<UiEvent> uiEventSink,
        Supplier<T> action
    ) {
        AtomicBoolean failed = new AtomicBoolean(false);
        return captureAround(
            telemetryOpt -> {
                if (telemetryOpt.isPresent()) {
                    emitCostEvent(taskId, phase, defaultModel, telemetryOpt.get(), uiEventSink);
                } else if (!failed.get()) {
                    uiEventSink.accept(UiEvent.cost(taskId, phase, defaultModel, 0, 0, BigDecimal.ZERO, true));
                }
            },
            () -> {
                try {
                    return action.get();
                } catch (RuntimeException ex) {
                    failed.set(true);
                    throw ex;
                }
            }
        );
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
