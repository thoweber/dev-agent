package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Telemetry event tracking per-phase token usage and cost updates (ADR-016, ADR-017).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record CostUpdatedEvent(
    String taskId,
    String cognitivePhase,
    String modelName,
    int promptTokens,
    int completionTokens,
    BigDecimal costUsd,
    boolean cacheHit,
    Instant timestamp
) implements UiEvent {
}
