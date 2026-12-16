package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LlmTelemetryRecorderTest {

    @AfterEach
    void tearDown() {
        LlmTelemetryRecorder.clear();
    }

    @Test
    @DisplayName("Given null delegate or null ChatResponse - when wrap and record called - then handles safely")
    void givenNullInputs_whenWrapAndRecord_thenHandlesSafely() {
        assertThatThrownBy(() -> LlmTelemetryRecorder.wrap(null))
            .isInstanceOf(NullPointerException.class);

        LlmTelemetryRecorder.startCapture();
        assertThatThrownBy(() -> LlmTelemetryRecorder.capture(null))
            .isInstanceOf(NullPointerException.class);
        assertThat(LlmTelemetryRecorder.consumeCapture()).isEmpty();
    }

    @Test
    @DisplayName("Given sequential responses with partial TokenUsage and blank modelName - when captured - then accumulates safely")
    void givenSequentialResponses_whenCaptured_thenAccumulatesTokensAndModelName() {
        ChatModel delegate = mock(ChatModel.class);
        ChatResponse first = ChatResponse.builder()
            .aiMessage(AiMessage.from("step-1"))
            .modelName("claude-sonnet-4-6")
            .tokenUsage(new TokenUsage(10, 5))
            .build();
        ChatResponse second = ChatResponse.builder()
            .aiMessage(AiMessage.from("step-2"))
            .modelName("   ")
            .tokenUsage(new TokenUsage(null, null))
            .build();
        ChatResponse third = ChatResponse.builder()
            .aiMessage(AiMessage.from("step-3"))
            .modelName("claude-opus-4")
            .build();
        when(delegate.chat(any(ChatRequest.class))).thenReturn(first, second, third);

        ChatModel wrapped = LlmTelemetryRecorder.wrap(delegate);
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("hi")).build();

        LlmTelemetryRecorder.startCapture();
        wrapped.doChat(request);
        wrapped.doChat(request);
        wrapped.doChat(request);
        LlmTelemetryRecorder.TokenTelemetry captured = LlmTelemetryRecorder.consumeCapture().orElseThrow();

        assertThat(captured.modelName()).isEqualTo("claude-opus-4");
        assertThat(captured.promptTokens()).isEqualTo(10);
        assertThat(captured.completionTokens()).isEqualTo(5);
    }
}
