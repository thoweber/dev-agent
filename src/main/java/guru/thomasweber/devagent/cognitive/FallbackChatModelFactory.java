package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.inject.Instance;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import static java.util.Objects.requireNonNull;

/**
 * Shared factory resolving active CDI {@link ChatModel} beans or deterministic launch-mode fallbacks
 * without duplicating supplier boilerplate.
 */
final class FallbackChatModelFactory {

    private FallbackChatModelFactory() {}

    static Supplier<LaunchMode> fixedLaunchMode(LaunchMode launchModeOverride) {
        LaunchMode validated = Objects.requireNonNull(launchModeOverride, "launchModeOverride must not be null");
        return () -> validated;
    }

    static Supplier<Optional<ChatModel>> toSupplier(Instance<ChatModel> chatModelInstance) {
        requireNonNull(chatModelInstance, "chatModelInstance must not be null");
        return () -> {
            if (chatModelInstance.isResolvable()) {
                return Optional.of(chatModelInstance.get());
            }
            return Optional.empty();
        };
    }

    static ChatModel resolveOrFallback(
        Supplier<Optional<ChatModel>> chatModelSupplier,
        LaunchMode launchMode,
        String testModeResponse,
        String normalModeResponse
    ) {
        return resolveOrDispatch(
            chatModelSupplier,
            launchMode,
            _ -> testModeResponse,
            _ -> normalModeResponse
        );
    }

    static ChatModel resolveOrDispatch(
        Supplier<Optional<ChatModel>> chatModelSupplier,
        LaunchMode launchMode,
        Function<ChatRequest, String> testResponseFn,
        Function<ChatRequest, String> normalResponseFn
    ) {
        Optional<ChatModel> resolved = chatModelSupplier.get();
        if (resolved.isPresent()) {
            return LlmTelemetryRecorder.wrap(resolved.get());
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
