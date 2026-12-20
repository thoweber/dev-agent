package guru.thomasweber.devagent.cognitive;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import guru.thomasweber.devagent.model.BudgetExceededException;
import guru.thomasweber.devagent.model.BudgetSnapshot;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.ModelCost;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmTelemetryRecorderTest {

    @Test
    @DisplayName("Given remediation invocation capturing token telemetry - when runWithCostTelemetry finishes - then emits CostUpdatedEvent with positive USD cost")
    void testRunWithCostTelemetryEmitsRemediationCost() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskId taskId = TaskId.of("TASK-TEL-1");

        String output = LlmTelemetryRecorder.runWithCostTelemetry(
            taskId,
            CognitivePhase.REMEDIATION,
            "remediation",
            events,
            () -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("fixed"))
                    .modelName("claude-sonnet-4-6")
                    .tokenUsage(new TokenUsage(10_000, 2_000))
                    .build());
                return "done";
            }
        );

        assertThat(output).isEqualTo("done");
        assertThat(events.events())
            .singleElement()
            .isInstanceOfSatisfying(CostUpdatedEvent.class, cost -> {
                assertThat(cost.taskId()).isEqualTo(taskId);
                assertThat(cost.cognitivePhase()).isEqualTo(CognitivePhase.REMEDIATION);
                assertThat(cost.modelName()).isEqualTo("claude-sonnet-4-6");
                assertThat(cost.promptTokens()).isEqualTo(10_000);
                assertThat(cost.completionTokens()).isEqualTo(2_000);
                assertThat(cost.modelCost().usd()).isEqualByComparingTo(new BigDecimal("0.060000"));
            });
    }

    @Test
    @DisplayName("Given blank model name and no-op Consumer sink - when runWithCostTelemetry finishes - then uses defaultModel safely")
    void testBlankModelUsesDefaultAndHandlesNoOpSink() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskId taskId = TaskId.of("TASK-TEL-2");

        LlmTelemetryRecorder.runWithCostTelemetry(
            taskId,
            CognitivePhase.REMEDIATION,
            "fallback-model",
            events,
            () -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("first"))
                    .modelName("")
                    .tokenUsage(new TokenUsage(300, 50))
                    .build());
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("second"))
                    .modelName("gemini-2.5-flash")
                    .tokenUsage(new TokenUsage(200, 50))
                    .build());
                return "ok";
            }
        );
        assertThat(events.events())
            .singleElement()
            .isInstanceOfSatisfying(CostUpdatedEvent.class, cost -> {
                assertThat(cost.modelName()).isEqualTo("gemini-2.5-flash");
                assertThat(cost.promptTokens()).isEqualTo(500);
                assertThat(cost.completionTokens()).isEqualTo(100);
                assertThat(cost.modelCost().usd()).isEqualByComparingTo(new BigDecimal("0.000400"));
            });

        String result = LlmTelemetryRecorder.runWithCostTelemetry(
            taskId,
            CognitivePhase.REMEDIATION,
            "fallback-model",
            _ -> {},
            () -> "silent"
        );
        assertThat(result).isEqualTo("silent");
    }

    @Test
    @DisplayName("Given action that succeeds after capturing tokens when sink throws - then invokes sink once and propagates sink exception directly")
    void testSinkExceptionPropagatesWhenActionSucceeds() {
        TaskId taskId = TaskId.of("TASK-TEL-SINK");
        IllegalStateException sinkFailure = new IllegalStateException("budget exceeded");
        AtomicInteger invocations = new AtomicInteger();

        assertThatThrownBy(() -> LlmTelemetryRecorder.runWithCostTelemetryOrCacheHit(
            taskId,
            CognitivePhase.GATEKEEPER,
            "gatekeeper",
            _ -> {
                invocations.incrementAndGet();
                throw sinkFailure;
            },
            () -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("ok"))
                    .modelName("gemini-2.5-flash")
                    .tokenUsage(new TokenUsage(500, 100))
                    .build());
                return "completed";
            }
        ))
            .isSameAs(sinkFailure);
        assertThat(invocations.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("Given action that captures usage then throws - when runWithCostTelemetry exits - then emits cost and preserves original exception")
    void testEmitsCapturedUsageOnActionFailure() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskId taskId = TaskId.of("TASK-TEL-ERR");

        assertThatThrownBy(() -> LlmTelemetryRecorder.runWithCostTelemetry(
            taskId,
            CognitivePhase.REMEDIATION,
            "remediation",
            events,
            () -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("partial"))
                    .modelName("gemini-2.5-flash")
                    .tokenUsage(new TokenUsage(400, 100))
                    .build());
                throw new IllegalStateException("downstream failure");
            }
        ))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("downstream failure");

        assertThat(events.events())
            .singleElement()
            .isInstanceOfSatisfying(CostUpdatedEvent.class, cost -> {
                assertThat(cost.promptTokens()).isEqualTo(400);
                assertThat(cost.completionTokens()).isEqualTo(100);
            });
    }

    @Test
    @DisplayName("Given telemetry emission failure during action failure - when runWithCostTelemetry exits - then preserves original exception with suppressed cause")
    void testPreservesOriginalExceptionWhenTelemetryEmissionFails() {
        TaskId taskId = TaskId.of("TASK-TEL-SUP");
        IllegalStateException emissionFailure = new IllegalStateException("sink broken");

        assertThatThrownBy(() -> LlmTelemetryRecorder.runWithCostTelemetry(
            taskId,
            CognitivePhase.REMEDIATION,
            "remediation",
            _ -> {
                throw emissionFailure;
            },
            () -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("partial"))
                    .modelName("gemini-2.5-flash")
                    .tokenUsage(new TokenUsage(100, 50))
                    .build());
                throw new IllegalArgumentException("primary failure");
            }
        ))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("primary failure")
            .satisfies(ex -> assertThat(ex.getSuppressed()).containsExactly(emissionFailure));
    }

    @Test
    @DisplayName("Given action throws and sink raises BudgetExceededException - when captureAround exits - then BudgetExceededException propagates with action failure suppressed")
    void testBudgetExceededPropagatesOverActionFailure() {
        TaskId taskId = TaskId.of("TASK-TEL-BUD");
        IllegalStateException actionFailure = new IllegalStateException("provider error");
        BudgetSnapshot snap = BudgetSnapshot.evaluate(taskId, ModelCost.of(10_000, new BigDecimal("3.00")), new BigDecimal("2.00"), 250_000);
        BudgetExceededException budgetEx = new BudgetExceededException(snap);

        assertThatThrownBy(() -> LlmTelemetryRecorder.runWithCostTelemetry(
            taskId,
            CognitivePhase.CODER,
            "coder",
            _ -> {
                throw budgetEx;
            },
            () -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("partial"))
                    .modelName("gemini-2.5-flash")
                    .tokenUsage(new TokenUsage(500, 100))
                    .build());
                throw actionFailure;
            }
        ))
            .isSameAs(budgetEx)
            .satisfies(ex -> assertThat(ex.getSuppressed()).containsExactly(actionFailure));
    }
}
