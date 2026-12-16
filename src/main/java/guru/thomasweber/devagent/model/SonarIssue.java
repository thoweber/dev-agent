package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.Objects;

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
    public SonarIssue {
        key = Objects.requireNonNullElse(key, "");
        rule = Objects.requireNonNullElse(rule, "");
        severity = Objects.requireNonNullElse(severity, "");
        component = Objects.requireNonNullElse(component, "");
        message = Objects.requireNonNullElse(message, "");
    }
}
