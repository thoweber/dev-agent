package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.Objects;

/**
 * Normalized GitHub Actions check-run summary with optional sanitized failure excerpt.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record CiCheckRun(
    long id,
    String name,
    String status,
    String conclusion,
    String detailsUrl,
    String logExcerpt
) {
    public CiCheckRun {
        name = Objects.requireNonNullElse(name, "");
        status = Objects.requireNonNullElse(status, "");
        conclusion = Objects.requireNonNullElse(conclusion, "");
        detailsUrl = Objects.requireNonNullElse(detailsUrl, "");
        logExcerpt = Objects.requireNonNullElse(logExcerpt, "");
    }
}
