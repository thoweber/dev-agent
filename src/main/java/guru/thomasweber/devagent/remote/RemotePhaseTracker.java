package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.ChatMessage;
import guru.thomasweber.devagent.model.TaskStateChangeEvent;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.workspace.SanitizedOutput;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.StateSocketService;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Instant;

import static java.util.Objects.nonNull;

/**
 * Emits non-locking worktree socket heartbeats and secret-redacted state transitions
 * during remote delivery stages (ADR-006, ADR-008, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class RemotePhaseTracker {

    private final StateSocketService socketService;
    private final @Nullable TaskPersistenceService persistenceService;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public RemotePhaseTracker(
        StateSocketService socketService,
        TaskPersistenceService persistenceService,
        SecretRedactionFilter secretFilter
    ) {
        this.socketService = socketService;
        this.persistenceService = persistenceService;
        this.secretFilter = secretFilter;
    }

    public RemotePhaseTracker(StateSocketService socketService, SecretRedactionFilter secretFilter) {
        this.socketService = socketService;
        this.persistenceService = null;
        this.secretFilter = secretFilter;
    }

    public void emitPhase(Path repoRoot, WorktreeState state, String phase, String message) {
        Instant now = Instant.now();
        SanitizedOutput sanitized = secretFilter.sanitize(message);
        WorktreeState updated = state.toBuilder()
            .status(TaskStatus.CI_POLLING)
            .updatedAt(now)
            .lastMessage(ChatMessage.of(sanitized.value()))
            .build();
        socketService.writeHeartbeat(repoRoot, updated);
        if (nonNull(persistenceService)) {
            try {
                persistenceService.recordStateChange(
                    TaskStateChangeEvent.builder()
                        .projectId(state.projectId().idString())
                        .taskId(state.taskId().value())
                        .newStatus(TaskStatus.CI_POLLING)
                        .phaseName(phase)
                        .stepSummary(sanitized.value())
                        .timestamp(now)
                        .build(),
                    sanitized
                );
            } catch (RuntimeException _) {
                // Non-blocking audit fallback when persistence runtime is unavailable
            }
        }
    }
}
