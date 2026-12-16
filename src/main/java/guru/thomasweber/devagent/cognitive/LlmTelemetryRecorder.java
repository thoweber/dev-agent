package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;

import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Thread-scoped recorder capturing actual {@link ChatResponse} model names and {@link TokenUsage}
 * across LangChain4j {@link ChatModel} invocations for accurate cost/token telemetry (ADR-016, ADR-017).
 */
final class LlmTelemetryRecorder {

    private static final ThreadLocal<TokenTelemetry> CURRENT = new ThreadLocal<>();

    private LlmTelemetryRecorder() {
    }

    record TokenTelemetry(String modelName, int promptTokens, int completionTokens) {
    }

    static void startCapture() {
        CURRENT.remove();
    }

    static void capture(ChatResponse response) {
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

    static Optional<TokenTelemetry> consumeCapture() {
        TokenTelemetry captured = CURRENT.get();
        CURRENT.remove();
        return Optional.ofNullable(captured);
    }

    static void clear() {
        CURRENT.remove();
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
