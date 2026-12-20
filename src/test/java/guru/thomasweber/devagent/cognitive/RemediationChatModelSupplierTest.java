package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import io.quarkus.runtime.LaunchMode;
import jakarta.enterprise.inject.Instance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RemediationChatModelSupplierTest {

    @Test
    @DisplayName("Given resolvable ChatModel CDI bean - when doChat called - then delegates to active bean and records telemetry")
    void givenResolvableBean_whenGet_thenReturnsBean() {
        ChatModel custom = mock(ChatModel.class);
        ChatResponse expected = ChatResponse.builder()
            .aiMessage(AiMessage.from("fixed"))
            .modelName("claude-sonnet-4-6")
            .tokenUsage(new TokenUsage(12, 8))
            .build();
        when(custom.chat(any(ChatRequest.class))).thenReturn(expected);
        @SuppressWarnings("unchecked")
        Instance<ChatModel> instance = mock(Instance.class);
        when(instance.isResolvable()).thenReturn(true);
        when(instance.get()).thenReturn(custom);

        RemediationChatModelSupplier supplier = new RemediationChatModelSupplier(instance);
        ChatRequest req = ChatRequest.builder().messages(UserMessage.from("fix")).build();
        LlmTelemetryRecorder.captureAround(
            capturedOpt -> {
                LlmTelemetryRecorder.TokenTelemetry captured = capturedOpt.orElseThrow();
                assertThat(captured.modelName()).isEqualTo("claude-sonnet-4-6");
                assertThat(captured.promptTokens()).isEqualTo(12);
                assertThat(captured.completionTokens()).isEqualTo(8);
            },
            () -> {
                ChatResponse actual = supplier.get().doChat(req);
                assertThat(actual).isSameAs(expected);
                return actual;
            }
        );
        verify(custom).chat(req);
    }

    @Test
    @DisplayName("Given unresolvable ChatModel CDI bean - when get() called in TEST and NORMAL modes - then returns deterministic fallback models")
    void givenNoRegisteredBean_whenGetCalled_thenHandlesLaunchModes() {
        @SuppressWarnings("unchecked")
        Instance<ChatModel> unresolvable = mock(Instance.class);
        when(unresolvable.isResolvable()).thenReturn(false);

        ChatRequest req = ChatRequest.builder().messages(UserMessage.from("fix build")).build();
        ChatModel testFallback = new RemediationChatModelSupplier(unresolvable, LaunchMode.TEST).get();
        ChatModel prodFallback = new RemediationChatModelSupplier(unresolvable, LaunchMode.NORMAL).get();

        assertThat(testFallback.doChat(req).aiMessage().text()).contains("offline test stub");
        assertThat(prodFallback.doChat(req).aiMessage().text()).contains("No ChatModel bean registered");
    }
}
