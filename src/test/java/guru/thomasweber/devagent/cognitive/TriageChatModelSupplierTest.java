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

class TriageChatModelSupplierTest {

    @Test
    @DisplayName("Given resolvable ChatModel CDI bean - when doChat called - then delegates to active bean and records telemetry")
    void givenResolvableBean_whenGet_thenReturnsBean() {
        ChatModel custom = mock(ChatModel.class);
        ChatResponse expected = ChatResponse.builder()
            .aiMessage(AiMessage.from("{\"action\":\"DISMISS\"}"))
            .modelName("claude-haiku-4-5")
            .tokenUsage(new TokenUsage(20, 5))
            .build();
        when(custom.chat(any(ChatRequest.class))).thenReturn(expected);
        @SuppressWarnings("unchecked")
        Instance<ChatModel> instance = mock(Instance.class);
        when(instance.isResolvable()).thenReturn(true);
        when(instance.get()).thenReturn(custom);

        TriageChatModelSupplier supplier = new TriageChatModelSupplier(instance);
        ChatRequest req = ChatRequest.builder().messages(UserMessage.from("triage")).build();
        LlmTelemetryRecorder.captureAround(
            capturedOpt -> {
                LlmTelemetryRecorder.TokenTelemetry captured = capturedOpt.orElseThrow();
                assertThat(captured.modelName()).isEqualTo("claude-haiku-4-5");
                assertThat(captured.promptTokens()).isEqualTo(20);
                assertThat(captured.completionTokens()).isEqualTo(5);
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
    @DisplayName("Given unresolvable ChatModel CDI bean - when get() called in TEST and NORMAL modes - then returns valid ReviewTriageDecision JSON")
    void givenNoRegisteredBean_whenGetCalled_thenReturnsTriageJson() {
        @SuppressWarnings("unchecked")
        Instance<ChatModel> unresolvable = mock(Instance.class);
        when(unresolvable.isResolvable()).thenReturn(false);

        ChatRequest req = ChatRequest.builder().messages(UserMessage.from("triage")).build();
        ChatModel testFallback = new TriageChatModelSupplier(unresolvable, LaunchMode.TEST).get();
        ChatModel prodFallback = new TriageChatModelSupplier(unresolvable, LaunchMode.NORMAL).get();

        assertThat(testFallback.doChat(req).aiMessage().text()).contains("\"action\":\"DISMISS\"");
        assertThat(prodFallback.doChat(req).aiMessage().text()).contains("\"action\":\"DEFER_TO_HUMAN\"");
    }
}
