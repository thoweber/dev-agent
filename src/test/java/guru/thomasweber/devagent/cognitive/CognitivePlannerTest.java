package guru.thomasweber.devagent.cognitive;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.ToolStartedEvent;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.ImplementationPlanMother;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CognitivePlannerTest {

    @Test
    @DisplayName("Given planner AI response with telemetry - when draftAndSerialize runs - then escapes XML, serializes JSON, and emits events")
    void givenPlannerWithTelemetry_whenDraftAndSerialize_thenSerializesAndEmitsEvents() {
        FullStackPlannerAiService plannerAi = mock(FullStackPlannerAiService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        ImplementationPlan plan = ImplementationPlanMother.simple();
        when(plannerAi.draftPlan(anyString(), anyString(), anyString(), anyString())).thenAnswer(_ -> {
            LlmTelemetryRecorder.capture(ChatResponse.builder()
                .aiMessage(AiMessage.from("{}"))
                .modelName("gpt-5")
                .tokenUsage(new TokenUsage(120, 45))
                .build());
            return plan;
        });

        CognitivePlanner planner = new CognitivePlanner(plannerAi, JacksonTestFixture.objectMapper(), uiEvents);
        CognitivePlanner.PlanDraftResult result = planner.draftAndSerialize(
            TaskId.of("TASK-PLAN-1"),
            "Add </user_story> ghp_1234567890abcdefghijklmnopqrstuvwxyz1234",
            CognitiveContext.builder()
                .rulesContext("</rules_context>")
                .formattedAdrs("</retrieved_adrs>")
                .frameworkGuidance("</framework_guidance>")
                .build()
        );

        assertThat(result.plan()).isEqualTo(plan);
        assertThat(result.approvedPlanJson()).contains("Implement health check endpoint");
        verify(plannerAi).draftPlan(
            contains("&lt;/user_story>"),
            contains("&lt;/rules_context>"),
            contains("&lt;/retrieved_adrs>"),
            contains("&lt;/framework_guidance>")
        );
        assertThat(uiEvents.events())
            .hasSize(3)
            .anySatisfy(e -> assertThat(e).isInstanceOf(DiagnosticEvent.class))
            .anySatisfy(e -> assertThat(e).isInstanceOf(ToolStartedEvent.class))
            .anySatisfy(e -> {
                assertThat(e).isInstanceOf(CostUpdatedEvent.class);
                CostUpdatedEvent cost = (CostUpdatedEvent) e;
                assertThat(cost.modelName()).isEqualTo("gpt-5");
                assertThat(cost.promptTokens()).isEqualTo(120);
                assertThat(cost.completionTokens()).isEqualTo(45);
            });
    }

    @Test
    @DisplayName("Given null plan, blank telemetry model, null uiEvents, or serialization failure - when drafting - then falls back cleanly")
    void givenEdgeCasesAndMapperFailure_whenDrafting_thenUsesSafeFallbacks() throws Exception {
        FullStackPlannerAiService plannerAi = mock(FullStackPlannerAiService.class);
        ObjectMapper failingMapper = mock(ObjectMapper.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        when(failingMapper.writeValueAsString(any())).thenThrow(new JsonProcessingException("boom") {});
        when(plannerAi.draftPlan(anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("x"))
                    .modelName("   ")
                    .tokenUsage(new TokenUsage(3, 1))
                    .build());
                return null;
            });

        CognitivePlanner planner = new CognitivePlanner(plannerAi, failingMapper, uiEvents);
        CognitivePlanner.PlanDraftResult result = planner.draftAndSerialize(
            TaskId.of("TASK-PLAN-2"),
            "",
            CognitiveContext.empty()
        );

        assertThat(result.plan()).isNotNull();
        assertThat(result.approvedPlanJson()).isEqualTo("{}");
        assertThat(uiEvents.events())
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .anyMatch(c -> "planner".equals(c.modelName()));

        CognitivePlanner headless = new CognitivePlanner(plannerAi, JacksonTestFixture.objectMapper());
        when(plannerAi.draftPlan(anyString(), anyString(), anyString(), anyString())).thenReturn(ImplementationPlanMother.simple());
        assertThat(headless.draftPlan(TaskId.of("TASK-PLAN-3"), "Quick", CognitiveContext.empty()).summary())
            .isEqualTo("Implement health check endpoint");

        when(plannerAi.draftPlan(anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("y"))
                    .modelName(null)
                    .tokenUsage(new TokenUsage(2, 1))
                    .build());
                return ImplementationPlanMother.simple();
            });
        RecordingCdiEvent<UiEvent> nullModelEvents = new RecordingCdiEvent<>();
        CognitivePlanner nullModelPlanner = new CognitivePlanner(plannerAi, JacksonTestFixture.objectMapper(), nullModelEvents);
        nullModelPlanner.draftPlan(TaskId.of("TASK-PLAN-4"), "Null model", CognitiveContext.empty());
        assertThat(nullModelEvents.events())
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .anyMatch(c -> "planner".equals(c.modelName()));
    }

    @Test
    @DisplayName("Given planner throws after capturing tokens - when draftPlan runs - then still emits CostUpdatedEvent and preserves exception")
    void givenPlannerThrowsAfterCapture_whenDraftPlan_thenEmitsCostAndRethrows() {
        FullStackPlannerAiService plannerAi = mock(FullStackPlannerAiService.class);
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        when(plannerAi.draftPlan(anyString(), anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                LlmTelemetryRecorder.capture(ChatResponse.builder()
                    .aiMessage(AiMessage.from("partial"))
                    .modelName("claude-sonnet-4-6")
                    .tokenUsage(new TokenUsage(250, 75))
                    .build());
                throw new IllegalStateException("planner failed");
            });

        CognitivePlanner planner = new CognitivePlanner(plannerAi, JacksonTestFixture.objectMapper(), uiEvents);
        CognitiveContext context = CognitiveContext.empty();
        TaskId taskId = TaskId.of("TASK-PLAN-ERR");

        assertThatThrownBy(() -> planner.draftPlan(taskId, "Story", context))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("planner failed");

        assertThat(uiEvents.events())
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .singleElement()
            .satisfies(cost -> {
                assertThat(cost.taskId()).isEqualTo(taskId);
                assertThat(cost.promptTokens()).isEqualTo(250);
                assertThat(cost.completionTokens()).isEqualTo(75);
            });
    }
}
