package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class UiEventModelsTest {

    @Test
    @DisplayName("Given typed UI event builders - when built and copied - then expose immutable payload fields")
    void givenTypedUiEventBuilders_whenBuilt_thenExposeImmutableFields() {
        Instant now = Instant.parse("2026-12-15T10:00:00Z");

        TokenDeltaEvent tokenEvent = TokenDeltaEvent.builder()
            .taskId(TaskId.of("TASK-501"))
            .phase("CODER")
            .modelName("claude-3-5-sonnet")
            .deltaText("public class Foo {}")
            .timestamp(now)
            .build();

        ToolStartedEvent toolEvent = ToolStartedEvent.builder()
            .taskId(TaskId.of("TASK-501"))
            .phase("CODER")
            .toolName("compileBackend")
            .targetSummary("module=core")
            .timestamp(now)
            .build();

        DiffApprovalEvent diffEvent = DiffApprovalEvent.builder()
            .taskId(TaskId.of("TASK-501"))
            .relativePath("src/main/java/Foo.java")
            .unifiedDiff("+ return 1;")
            .approved(true)
            .decisionReason("Approved by gatekeeper")
            .timestamp(now)
            .build();

        DiagnosticEvent diagnosticEvent = DiagnosticEvent.builder()
            .taskId(TaskId.of("TASK-501"))
            .phase("PRE_COMMIT")
            .level(DiagnosticLevel.WARN)
            .message("Potential high-entropy token")
            .timestamp(now)
            .build();

        CostUpdatedEvent costEvent = CostUpdatedEvent.builder()
            .taskId(TaskId.of("TASK-501"))
            .cognitivePhase(CognitivePhase.RETROSPECTIVE)
            .modelName("gemini-2.5-pro")
            .promptTokens(1000)
            .completionTokens(250)
            .modelCost(ModelCost.of(1250L, new BigDecimal("0.015000")))
            .cacheHit(false)
            .timestamp(now)
            .build();

        List<UiEvent> stream = List.of(tokenEvent, toolEvent, diffEvent, diagnosticEvent, costEvent);
        assertThat(stream).hasSize(5);
        assertThat(tokenEvent.toBuilder().deltaText("updated").build().deltaText()).isEqualTo("updated");
        assertThat(toolEvent.toBuilder().toolName("runBackendTest").build().toolName()).isEqualTo("runBackendTest");
        assertThat(diffEvent.toBuilder().approved(false).build().approved()).isFalse();
        assertThat(diagnosticEvent.toBuilder().level(DiagnosticLevel.ERROR).build().level()).isEqualTo(DiagnosticLevel.ERROR);
        assertThat(costEvent.toBuilder().cacheHit(true).build().cacheHit()).isTrue();
    }
}
