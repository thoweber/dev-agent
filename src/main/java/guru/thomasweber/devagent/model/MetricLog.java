package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.math.BigDecimal;
import java.time.Instant;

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
    public static MetricLogBuilder builder() {
        return new MetricLogBuilder()
            .id(0L)
            .taskRunId(0L)
            .phaseName("")
            .cognitivePhase(CognitivePhase.PLANNING)
            .modelName("")
            .costUsd(BigDecimal.ZERO)
            .retrievedAdrs("")
            .createdAt(Instant.EPOCH);
    }
}
