package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.ReviewComment;
import guru.thomasweber.devagent.model.ReviewThread;

import java.time.Instant;
import java.util.List;

/**
 * Object Mother factory providing canonical fixtures for {@link ReviewThread} and {@link ReviewComment}.
 */
public final class ReviewThreadMother {

    private ReviewThreadMother() {}

    public static ReviewComment botComment(String id, String body) {
        return ReviewComment.builder()
            .id(id)
            .authorLogin("coderabbitai[bot]")
            .botAuthor(true)
            .body(body)
            .createdAt(Instant.parse("2026-12-03T12:00:00Z"))
            .build();
    }

    public static ReviewComment humanComment(String id, String login, String body) {
        return ReviewComment.builder()
            .id(id)
            .authorLogin(login)
            .botAuthor(false)
            .body(body)
            .createdAt(Instant.parse("2026-12-03T12:05:00Z"))
            .build();
    }

    public static ReviewThread.ReviewThreadBuilder builder(String threadId) {
        return ReviewThread.builder()
            .threadId(threadId)
            .resolved(false)
            .outdated(false)
            .path("src/main/java/App.java")
            .line(24)
            .originalLine(24)
            .comments(List.of(botComment("RC-" + threadId, "Please check null handling.")));
    }

    public static ReviewThread unresolvedCodeRabbit(String threadId, String path, String body) {
        return builder(threadId)
            .path(path)
            .comments(List.of(botComment("RC-" + threadId, body)))
            .build();
    }

    public static ReviewThread humanOverride(String threadId, String humanLogin) {
        return builder(threadId)
            .comments(List.of(
                botComment("RC-1", "Consider refactoring."),
                humanComment("RC-2", humanLogin, "Keep it as-is for now.")
            ))
            .build();
    }
}
