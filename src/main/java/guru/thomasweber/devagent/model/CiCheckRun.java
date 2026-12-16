package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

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
    public static CiCheckRunBuilder builder() {
        return new CiCheckRunBuilder()
            .name("")
            .status("")
            .conclusion("")
            .detailsUrl("")
            .logExcerpt("");
    }
}
