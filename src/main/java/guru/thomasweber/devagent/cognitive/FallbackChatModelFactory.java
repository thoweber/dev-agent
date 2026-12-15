package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.inject.Instance;

import java.util.Objects;
import java.util.function.Function;

import static java.util.Objects.nonNull;

/**
 * Shared factory resolving active CDI {@link ChatModel} beans or deterministic launch-mode fallbacks
 * without duplicating supplier boilerplate.
 */
final class FallbackChatModelFactory {

    private FallbackChatModelFactory() {}

    static ChatModel resolveOrFallback(
        Instance<ChatModel> chatModelInstance,
        LaunchMode launchMode,
        String testModeResponse,
        String normalModeResponse
    ) {
        return resolveOrDispatch(
            chatModelInstance,
            launchMode,
            _ -> testModeResponse,
            _ -> normalModeResponse
        );
    }

    static ChatModel resolveOrDispatch(
        Instance<ChatModel> chatModelInstance,
        LaunchMode launchMode,
        Function<ChatRequest, String> testResponseFn,
        Function<ChatRequest, String> normalResponseFn
    ) {
        if (nonNull(chatModelInstance) && chatModelInstance.isResolvable()) {
            return LlmTelemetryRecorder.wrap(chatModelInstance.get());
        }
        LaunchMode effectiveMode = Objects.requireNonNullElseGet(launchMode, LaunchMode::current);
        Function<ChatRequest, String> selector = normalResponseFn;
        if (effectiveMode == LaunchMode.TEST) {
            selector = testResponseFn;
        }
        Function<ChatRequest, String> activeSelector = selector;
        return LlmTelemetryRecorder.wrap(new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder()
                    .aiMessage(AiMessage.from(activeSelector.apply(request)))
                    .build();
            }
        });
    }
}
