package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Sealed typed UI event contract decoupling cognitive orchestration from CLI/TUI presentation (ADR-016).
 */
@RegisterForReflection
public sealed interface UiEvent permits TokenDeltaEvent, ToolStartedEvent, DiffApprovalEvent, DiagnosticEvent, CostUpdatedEvent {

    static DiagnosticEvent diagnostic(String taskId, String phase, DiagnosticLevel level, String message) {
        return DiagnosticEvent.builder()
            .taskId(taskId)
            .phase(phase)
            .level(level)
            .message(message)
            .timestamp(Instant.now())
            .build();
    }

    static DiagnosticEvent info(String taskId, String phase, String message) {
        return diagnostic(taskId, phase, DiagnosticLevel.INFO, message);
    }

    static DiagnosticEvent warn(String taskId, String phase, String message) {
        return diagnostic(taskId, phase, DiagnosticLevel.WARN, message);
    }

    static DiagnosticEvent error(String taskId, String phase, String message) {
        return diagnostic(taskId, phase, DiagnosticLevel.ERROR, message);
    }

    static ToolStartedEvent toolStarted(String taskId, String phase, String toolName, String targetSummary) {
        return ToolStartedEvent.builder()
            .taskId(taskId)
            .phase(phase)
            .toolName(toolName)
            .targetSummary(targetSummary)
            .timestamp(Instant.now())
            .build();
    }

    static CostUpdatedEvent cost(
        String taskId,
        String cognitivePhase,
        String modelName,
        int promptTokens,
        int completionTokens
    ) {
        return cost(taskId, cognitivePhase, modelName, promptTokens, completionTokens, BigDecimal.ZERO, false);
    }

    static CostUpdatedEvent cost(
        String taskId,
        String cognitivePhase,
        String modelName,
        int promptTokens,
        int completionTokens,
        BigDecimal costUsd,
        boolean cacheHit
    ) {
        return CostUpdatedEvent.builder()
            .taskId(taskId)
            .cognitivePhase(cognitivePhase)
            .modelName(modelName)
            .promptTokens(promptTokens)
            .completionTokens(completionTokens)
            .costUsd(Objects.requireNonNullElse(costUsd, BigDecimal.ZERO))
            .cacheHit(cacheHit)
            .timestamp(Instant.now())
            .build();
    }

    static TokenDeltaEvent tokenDelta(String taskId, String phase, String modelName, String deltaText) {
        return TokenDeltaEvent.builder()
            .taskId(taskId)
            .phase(phase)
            .modelName(modelName)
            .deltaText(deltaText)
            .timestamp(Instant.now())
            .build();
    }
}
