package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;
import java.util.Objects;

/**
 * GraphQL Pull Request review thread metadata and ordered comments.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record ReviewThread(
    String threadId,
    boolean resolved,
    boolean outdated,
    String path,
    Integer line,
    Integer originalLine,
    List<ReviewComment> comments
) {
    public ReviewThread {
        comments = List.copyOf(Objects.requireNonNullElse(comments, List.of()));
    }
}
