package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;

/**
 * Telemetry event tracking per-phase token usage and cost updates (ADR-016, ADR-017).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record CostUpdatedEvent(
    TaskId taskId,
    CognitivePhase cognitivePhase,
    String modelName,
    int promptTokens,
    int completionTokens,
    ModelCost modelCost,
    boolean cacheHit,
    Instant timestamp
) implements UiEvent {
}
