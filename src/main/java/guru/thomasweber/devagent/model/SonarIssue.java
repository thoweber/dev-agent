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
    public static class SonarIssueBuilder {
        private String key = "";
        private String rule = "";
        private String severity = "";
        private String component = "";
        private Integer line = 0;
        private String message = "";
    }
}
