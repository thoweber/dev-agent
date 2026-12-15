package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiffApprovalEvent;
import guru.thomasweber.devagent.model.TokenDeltaEvent;
import guru.thomasweber.devagent.model.ToolStartedEvent;
import guru.thomasweber.devagent.model.UiEvent;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Secret-scrubbing typed UI event publisher bridging headless CLI execution and interactive TUI shells (ADR-016).
 */
@ApplicationScoped
@RegisterForReflection
public class UiEventPublisher {

    private final Event<UiEvent> cdiEvent;
    private final SecretRedactionFilter secretFilter;
    private final List<Consumer<UiEvent>> sinks = new CopyOnWriteArrayList<>();

    @Inject
    public UiEventPublisher(Event<UiEvent> cdiEvent, SecretRedactionFilter secretFilter) {
        this.cdiEvent = cdiEvent;
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public UiEventPublisher() {
        this(null, new SecretRedactionFilter());
    }

    public void registerSink(Consumer<UiEvent> sink) {
        if (nonNull(sink)) {
            sinks.add(sink);
        }
    }

    public void unregisterSink(Consumer<UiEvent> sink) {
        if (nonNull(sink)) {
            sinks.remove(sink);
        }
    }

    public void publish(UiEvent event) {
        if (isNull(event)) {
            return;
        }
        UiEvent sanitized = sanitize(event);
        if (nonNull(cdiEvent)) {
            cdiEvent.fire(sanitized);
        }
        for (Consumer<UiEvent> sink : sinks) {
            sink.accept(sanitized);
        }
    }

    private UiEvent sanitize(UiEvent event) {
        return switch (event) {
            case TokenDeltaEvent token -> token.toBuilder()
                .deltaText(scrub(token.deltaText()))
                .build();
            case ToolStartedEvent tool -> tool.toBuilder()
                .targetSummary(scrub(tool.targetSummary()))
                .build();
            case DiffApprovalEvent diff -> diff.toBuilder()
                .decisionReason(scrub(diff.decisionReason()))
                .build();
            case DiagnosticEvent diagnostic -> diagnostic.toBuilder()
                .message(scrub(diagnostic.message()))
                .build();
            case CostUpdatedEvent cost -> cost;
        };
    }

    private String scrub(String raw) {
        if (isNull(raw)) {
            return null;
        }
        return secretFilter.sanitize(raw).value();
    }
}
