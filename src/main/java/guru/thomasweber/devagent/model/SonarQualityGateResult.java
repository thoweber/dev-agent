package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.util.List;

/**
 * SonarCloud Quality Gate status and associated unresolved issues.
 */
@RegisterForReflection
public record SonarQualityGateResult(
    String status,
    List<SonarIssue> issues
) {
    public SonarQualityGateResult {
        issues = List.copyOf(issues);
    }
}
