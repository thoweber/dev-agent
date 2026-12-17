package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;

/**
 * Event emitted when a workspace diff requires or receives approval (ADR-016).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record DiffApprovalEvent(
    TaskId taskId,
    String relativePath,
    String unifiedDiff,
    boolean approved,
    String decisionReason,
    Instant timestamp
) implements UiEvent {
}
