package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class TelemetryChatModelListenerTest {

    @Test
    @DisplayName("Given active telemetry scope - when ChatModelListener receives response twice - then captures tokens once without double-counting")
    void testListenerCapturesResponseOnceInsideScopedValue() {
        TelemetryChatModelListener listener = new TelemetryChatModelListener();
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskId taskId = TaskId.of("TASK-LISTENER-1");
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("hi")).build();
        ChatResponse response = ChatResponse.builder()
            .aiMessage(AiMessage.from("hello"))
            .modelName("gemini-2.5-flash")
            .tokenUsage(new TokenUsage(100, 50))
            .build();
        ChatModelResponseContext context = new ChatModelResponseContext(response, request, ModelProvider.OTHER, Map.of());

        LlmTelemetryRecorder.runWithCostTelemetry(taskId, CognitivePhase.CODER, "coder", events, () -> {
            listener.onResponse(context);
            // Same ChatResponse reference seen again via wrapper + listener must not double-count
            listener.onResponse(context);
            return "ok";
        });

        assertThat(events.events())
            .singleElement()
            .isInstanceOfSatisfying(CostUpdatedEvent.class, cost -> {
                assertThat(cost.taskId()).isEqualTo(taskId);
                assertThat(cost.modelName()).isEqualTo("gemini-2.5-flash");
                assertThat(cost.promptTokens()).isEqualTo(100);
                assertThat(cost.completionTokens()).isEqualTo(50);
            });
    }

    @Test
    @DisplayName("Given no active telemetry scope - when ChatModelListener receives response - then ignores safely")
    void testListenerOutsideScopeIsNoOp() {
        TelemetryChatModelListener listener = new TelemetryChatModelListener();
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("hi")).build();
        ChatResponse response = ChatResponse.builder()
            .aiMessage(AiMessage.from("hello"))
            .modelName("gemini-2.5-flash")
            .tokenUsage(new TokenUsage(10, 5))
            .build();

        assertThatCode(() -> listener.onResponse(new ChatModelResponseContext(response, request, ModelProvider.OTHER, Map.of())))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("Given responses with missing token usage, null counts, and blank follow-up model name - when merging - then preserves first model and handles nulls safely")
    void testMergesNullUsageAndBlankFollowUpModelName() {
        TelemetryChatModelListener listener = new TelemetryChatModelListener();
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskId taskId = TaskId.of("TASK-LISTENER-MERGE");
        ChatRequest request = ChatRequest.builder().messages(UserMessage.from("hi")).build();

        ChatResponse first = ChatResponse.builder()
            .aiMessage(AiMessage.from("1"))
            .modelName("gemini-2.5-flash")
            .tokenUsage(null)
            .build();
        ChatResponse second = ChatResponse.builder()
            .aiMessage(AiMessage.from("2"))
            .modelName("")
            .tokenUsage(new TokenUsage(null, null))
            .build();
        ChatResponse third = ChatResponse.builder()
            .aiMessage(AiMessage.from("3"))
            .modelName("claude-sonnet-4-6")
            .tokenUsage(new TokenUsage(40, 10))
            .build();

        LlmTelemetryRecorder.runWithCostTelemetry(taskId, CognitivePhase.CODER, "coder", events, () -> {
            listener.onResponse(new ChatModelResponseContext(first, request, ModelProvider.OTHER, Map.of()));
            listener.onResponse(new ChatModelResponseContext(second, request, ModelProvider.OTHER, Map.of()));
            listener.onResponse(new ChatModelResponseContext(third, request, ModelProvider.OTHER, Map.of()));
            return "done";
        });

        assertThat(events.events())
            .singleElement()
            .isInstanceOfSatisfying(CostUpdatedEvent.class, cost -> {
                assertThat(cost.modelName()).isEqualTo("claude-sonnet-4-6");
                assertThat(cost.promptTokens()).isEqualTo(40);
                assertThat(cost.completionTokens()).isEqualTo(10);
            });
    }
}
