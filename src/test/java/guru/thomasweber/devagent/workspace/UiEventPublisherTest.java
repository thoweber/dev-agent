package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiagnosticLevel;
import guru.thomasweber.devagent.model.DiffApprovalEvent;
import guru.thomasweber.devagent.model.TokenDeltaEvent;
import guru.thomasweber.devagent.model.ToolStartedEvent;
import guru.thomasweber.devagent.model.UiEvent;
import jakarta.enterprise.event.Event;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class UiEventPublisherTest {

    @Test
    @DisplayName("Given UiEvent payloads containing credentials - when published - then scrubs secrets before CDI and listener dispatch")
    @SuppressWarnings("unchecked")
    void givenSecretsInUiEvents_whenPublished_thenScrubsBeforeDispatch() {
        Event<UiEvent> cdiEvent = mock(Event.class);
        UiEventPublisher publisher = new UiEventPublisher(cdiEvent, new SecretRedactionFilter());
        List<UiEvent> observed = new ArrayList<>();
        publisher.registerSink(observed::add);

        String secret = "ghp_1234567890abcdefghijklmnopqrstuvwxyz1234";
        Instant now = Instant.now();

        publisher.publish(TokenDeltaEvent.builder()
            .taskId("TASK-1")
            .phase("CODER")
            .modelName("claude")
            .deltaText("token=" + secret)
            .timestamp(now)
            .build());
        publisher.publish(ToolStartedEvent.builder()
            .taskId("TASK-1")
            .phase("CODER")
            .toolName("readWorkspaceFile")
            .targetSummary("Authorization: Bearer " + secret)
            .timestamp(now)
            .build());
        publisher.publish(DiffApprovalEvent.builder()
            .taskId("TASK-1")
            .relativePath("src/App.java")
            .unifiedDiff("+ class App {}")
            .approved(false)
            .decisionReason("Rejected with token=" + secret)
            .timestamp(now)
            .build());
        publisher.publish(DiagnosticEvent.builder()
            .taskId("TASK-1")
            .phase("PRE_COMMIT")
            .level(DiagnosticLevel.WARN)
            .message("Found " + secret)
            .timestamp(now)
            .build());
        publisher.publish(CostUpdatedEvent.builder()
            .taskId("TASK-1")
            .cognitivePhase("CODER")
            .modelName("claude")
            .promptTokens(10)
            .completionTokens(5)
            .costUsd(BigDecimal.ZERO)
            .cacheHit(false)
            .timestamp(now)
            .build());

        ArgumentCaptor<UiEvent> captor = ArgumentCaptor.forClass(UiEvent.class);
        verify(cdiEvent, times(5)).fire(captor.capture());

        assertThat(observed).hasSize(5);
        assertThat(((TokenDeltaEvent) observed.get(0)).deltaText()).doesNotContain(secret).contains("***REDACTED_CREDENTIAL***");
        assertThat(((ToolStartedEvent) observed.get(1)).targetSummary()).doesNotContain(secret);
        assertThat(((DiffApprovalEvent) observed.get(2)).decisionReason()).doesNotContain(secret);
        assertThat(((DiagnosticEvent) observed.get(3)).message()).doesNotContain(secret);

        UiEventPublisher noCdi = new UiEventPublisher();
        noCdi.registerSink(null);
        noCdi.publish(null);
        noCdi.publish(DiagnosticEvent.builder().taskId("T").phase("P").level(DiagnosticLevel.INFO).message(null).timestamp(now).build());
        noCdi.unregisterSink(null);
        publisher.unregisterSink(observed::add);
    }
}
