package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Immutable domain model mirroring {@code metric_logs} records (ADR-012, ADR-017).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record MetricLog(
    Long id,
    Long taskRunId,
    String phaseName,
    CognitivePhase cognitivePhase,
    String modelName,
    int promptTokens,
    int completionTokens,
    BigDecimal costUsd,
    boolean cacheHit,
    String retrievedAdrs,
    Instant createdAt
) {
    public MetricLog {
        taskRunId = Objects.requireNonNullElse(taskRunId, 0L);
    }
}
