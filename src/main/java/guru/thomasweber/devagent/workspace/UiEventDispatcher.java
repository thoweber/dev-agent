package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiffApprovalEvent;
import guru.thomasweber.devagent.model.TokenDeltaEvent;
import guru.thomasweber.devagent.model.ToolStartedEvent;
import guru.thomasweber.devagent.model.UiEvent;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Secret-scrubbing CDI {@link UiEvent} observer bridging headless CLI execution and interactive TUI sinks (ADR-016).
 */
@ApplicationScoped
@RegisterForReflection
public class UiEventDispatcher {

    private final SecretRedactionFilter secretFilter;
    private final List<Consumer<UiEvent>> sinks = new CopyOnWriteArrayList<>();

    @Inject
    public UiEventDispatcher(SecretRedactionFilter secretFilter) {
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public UiEventDispatcher() {
        this(new SecretRedactionFilter());
    }

    public void onUiEvent(@Observes UiEvent event) {
        if (isNull(event)) {
            return;
        }
        UiEvent sanitized = sanitize(event);
        for (Consumer<UiEvent> sink : sinks) {
            sink.accept(sanitized);
        }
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
