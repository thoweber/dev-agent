package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.inject.Instance;

import java.util.Objects;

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
        if (nonNull(chatModelInstance) && chatModelInstance.isResolvable()) {
            return chatModelInstance.get();
        }
        LaunchMode effectiveMode = Objects.requireNonNullElseGet(launchMode, LaunchMode::current);
        String response;
        if (effectiveMode == LaunchMode.TEST) {
            response = testModeResponse;
        } else {
            response = normalModeResponse;
        }
        return fixedResponseModel(response);
    }

    private static ChatModel fixedResponseModel(String responseText) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder()
                    .aiMessage(AiMessage.from(responseText))
                    .build();
            }
        };
    }
}
