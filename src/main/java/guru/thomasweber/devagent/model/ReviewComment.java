package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.time.Instant;

/**
 * Single comment inside a Pull Request review thread.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record ReviewComment(
    String id,
    String authorLogin,
    boolean botAuthor,
    String body,
    Instant createdAt
) {
}
