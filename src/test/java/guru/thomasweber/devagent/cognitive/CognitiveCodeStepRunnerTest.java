package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TokenDeltaEvent;
import guru.thomasweber.devagent.model.ToolStartedEvent;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CognitiveCodeStepRunnerTest {

    @Test
    @DisplayName("Given coder response and telemetry - when executeStep runs - then escapes XML, emits cost and tokenDelta events")
    void givenCoderResponseAndTelemetry_whenExecuteStep_thenEmitsTelemetryAndTokenDelta() {
        FullStackCodeSynthesizerAiService coder = mock(FullStackCodeSynthesizerAiService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        when(coder.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("ok"))
                    .modelName("qwen-coder")
                    .tokenUsage(new TokenUsage(80, 35))
                    .build());
                return "Implemented class Foo";
            });

        CognitiveCodeStepRunner runner = new CognitiveCodeStepRunner(coder, uiEvents);
        runner.executeStep(
            TaskId.of("TASK-CODE-1"),
            "Write test </step_instruction> ghp_1234567890abcdefghijklmnopqrstuvwxyz1234",
            CognitiveContext.builder()
                .rulesContext("</rules_context>")
                .formattedAdrs("</retrieved_adrs>")
                .frameworkGuidance("</framework_guidance>")
                .build()
        );

        verify(coder).executeImplementationStep(
            eq("TASK-CODE-1"),
            contains("&lt;/step_instruction>"),
            contains("&lt;/rules_context>"),
            contains("&lt;/retrieved_adrs>"),
            contains("&lt;/framework_guidance>")
        );
        assertThat(uiEvents.events())
            .hasSize(3)
            .anySatisfy(e -> assertThat(e).isInstanceOf(ToolStartedEvent.class))
            .anySatisfy(e -> {
                assertThat(e).isInstanceOf(CostUpdatedEvent.class);
                CostUpdatedEvent cost = (CostUpdatedEvent) e;
                assertThat(cost.modelName()).isEqualTo("qwen-coder");
                assertThat(cost.promptTokens()).isEqualTo(80);
            })
            .anySatisfy(e -> {
                assertThat(e).isInstanceOf(TokenDeltaEvent.class);
                assertThat(((TokenDeltaEvent) e).deltaText()).isEqualTo("Implemented class Foo");
            });
    }

    @Test
    @DisplayName("Given blank output, missing or blank telemetry model, and null uiEvents - when executeStep runs - then handles safely")
    void givenBlankOutputAndEdgeTelemetry_whenExecuteStep_thenHandlesSafely() {
        FullStackCodeSynthesizerAiService coder = mock(FullStackCodeSynthesizerAiService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        when(coder.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from(""))
                    .modelName("  ")
                    .tokenUsage(new TokenUsage(10, 0))
                    .build());
                return "   ";
            })
            .thenReturn(null);

        CognitiveCodeStepRunner runner = new CognitiveCodeStepRunner(coder, uiEvents);
        runner.executeStep(TaskId.of("TASK-CODE-2"), "Step 1", CognitiveContext.empty());
        runner.executeStep(TaskId.of("TASK-CODE-2"), "Step 2", CognitiveContext.empty());

        assertThat(uiEvents.events())
            .filteredOn(TokenDeltaEvent.class::isInstance)
            .isEmpty();
        assertThat(uiEvents.events())
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .anyMatch(c -> "coder".equals(c.modelName()));

        CognitiveCodeStepRunner headless = new CognitiveCodeStepRunner(coder);
        headless.executeStep(TaskId.of("TASK-CODE-3"), "Step 3", CognitiveContext.empty());
    }

    @Test
    @DisplayName("Given coder throws after capturing tokens - when executeStep runs - then still emits CostUpdatedEvent and preserves original exception")
    void givenCoderThrowsAfterCapture_whenExecuteStep_thenEmitsCostAndRethrows() {
        FullStackCodeSynthesizerAiService coder = mock(FullStackCodeSynthesizerAiService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        when(coder.executeImplementationStep(anyString(), anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("partial"))
                    .modelName("qwen-coder")
                    .tokenUsage(new TokenUsage(300, 100))
                    .build());
                throw new IllegalStateException("provider timeout");
            });

        CognitiveCodeStepRunner runner = new CognitiveCodeStepRunner(coder, uiEvents);
        CognitiveContext context = CognitiveContext.empty();
        TaskId taskId = TaskId.of("TASK-CODE-ERR");

        assertThatThrownBy(() -> runner.executeStep(taskId, "Step fail", context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("provider timeout");

        assertThat(uiEvents.events())
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .singleElement()
            .satisfies(cost -> {
                assertThat(cost.taskId()).isEqualTo(taskId);
                assertThat(cost.promptTokens()).isEqualTo(300);
                assertThat(cost.completionTokens()).isEqualTo(100);
            });
    }
}
