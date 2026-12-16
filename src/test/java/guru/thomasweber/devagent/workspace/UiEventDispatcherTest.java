package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiagnosticLevel;
import guru.thomasweber.devagent.model.DiffApprovalEvent;
import guru.thomasweber.devagent.model.TokenDeltaEvent;
import guru.thomasweber.devagent.model.ToolStartedEvent;
import guru.thomasweber.devagent.model.UiEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

class UiEventDispatcherTest {

    @Test
    @DisplayName("Given registered and unregistered sinks - when onUiEvent fires all event types - then scrubs secrets and dispatches safely")
    void givenRegisteredSinks_whenOnUiEventFiresAllVariants_thenScrubsAndDispatches() {
        UiEventDispatcher dispatcher = new UiEventDispatcher();
        List<UiEvent> received = new ArrayList<>();
        Consumer<UiEvent> sink = received::add;
        dispatcher.registerSink(null);
        dispatcher.registerSink(sink);

        dispatcher.onUiEvent(null);
        dispatcher.onUiEvent(UiEvent.tokenDelta(
            "T-1", "CODER", "qwen", "token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234"
        ));
        dispatcher.onUiEvent(UiEvent.toolStarted("T-1", "PLANNING", "GitHub", null));
        dispatcher.onUiEvent(DiffApprovalEvent.builder()
            .taskId("T-1")
            .relativePath("src/A.java")
            .unifiedDiff("+ class A {}")
            .approved(false)
            .decisionReason("secret=sk-ant-api03-secretvalue123456789012345")
            .timestamp(Instant.now())
            .build());
        dispatcher.onUiEvent(UiEvent.diagnostic("T-1", "DIAG", DiagnosticLevel.WARN, "password=my-secret-value"));
        dispatcher.onUiEvent(UiEvent.cost("T-1", "CODER", "claude", 10, 5, BigDecimal.valueOf(0.01), false));
        dispatcher.onUiEvent(UiEvent.error("T-1", "DIAG", "token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234"));

        assertThat(received).hasSize(6);
        assertThat(((TokenDeltaEvent) received.get(0)).deltaText()).doesNotContain("ghp_1234567890");
        assertThat(((ToolStartedEvent) received.get(1)).targetSummary()).isEmpty();
        assertThat(((DiffApprovalEvent) received.get(2)).decisionReason()).doesNotContain("sk-ant-api03");
        assertThat(((DiagnosticEvent) received.get(3)).message()).contains("***REDACTED");
        assertThat(((CostUpdatedEvent) received.get(4)).modelName()).isEqualTo("claude");
        assertThat(((DiagnosticEvent) received.get(5)).level()).isEqualTo(DiagnosticLevel.ERROR);
        assertThat(((DiagnosticEvent) received.get(5)).message()).doesNotContain("ghp_1234567890");

        dispatcher.unregisterSink(null);
        dispatcher.unregisterSink(sink);
        dispatcher.onUiEvent(UiEvent.info("T-1", "CODER", "after unregister"));
        assertThat(received).hasSize(6);

        UiEventDispatcher withNullFilter = new UiEventDispatcher(null);
        List<UiEvent> secondary = new ArrayList<>();
        withNullFilter.registerSink(secondary::add);
        withNullFilter.onUiEvent(UiEvent.warn("T-2", "GATE", "Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"));
        assertThat(secondary).hasSize(1);
        assertThat(((DiagnosticEvent) secondary.getFirst()).message()).doesNotContain("eyJhbGci");
    }
}
