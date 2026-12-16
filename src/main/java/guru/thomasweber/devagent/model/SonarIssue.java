package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

/**
 * Unresolved SonarCloud rule violation fetched for automated remediation.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record SonarIssue(
    String key,
    String rule,
    String severity,
    String component,
    Integer line,
    String message
) {
    public static SonarIssueBuilder builder() {
        return new SonarIssueBuilder()
            .key("")
            .rule("")
            .severity("")
            .component("")
            .line(0)
            .message("");
    }
}
