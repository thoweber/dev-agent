package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;

/**
 * Streaming token/output delta emitted by cognitive personas (ADR-016).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record TokenDeltaEvent(
    TaskId taskId,
    String phase,
    String modelName,
    String deltaText,
    Instant timestamp
) implements UiEvent {
}
