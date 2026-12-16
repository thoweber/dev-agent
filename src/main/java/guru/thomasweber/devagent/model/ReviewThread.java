package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;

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
        comments = List.copyOf(comments);
    }

    public static class ReviewThreadBuilder {
        private String threadId = "";
        private String path = "";
        private Integer line = 0;
        private Integer originalLine = 0;
        private List<ReviewComment> comments = List.of();
    }
}
