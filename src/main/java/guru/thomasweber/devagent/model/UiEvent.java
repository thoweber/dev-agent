package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Sealed typed UI event contract decoupling cognitive orchestration from CLI/TUI presentation (ADR-016).
 */
@RegisterForReflection
public sealed interface UiEvent permits TokenDeltaEvent, ToolStartedEvent, DiffApprovalEvent, DiagnosticEvent, CostUpdatedEvent {
}
