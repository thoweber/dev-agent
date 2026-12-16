package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;
import java.util.Objects;

/**
 * Reflection-registered JSON DTOs for SonarCloud Web API payloads.
 */
@RegisterForReflection
public final class SonarCloudDtos {

    private SonarCloudDtos() {}

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProjectStatusDto(String status) {
        public ProjectStatusDto {
            status = Objects.requireNonNullElse(status, "");
        }
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SonarQualityGateResponse(ProjectStatusDto projectStatus) {
        public SonarQualityGateResponse {
            projectStatus = Objects.requireNonNullElseGet(projectStatus, () -> new ProjectStatusDto(""));
        }
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SonarIssueItem(
        String key,
        String rule,
        String severity,
        String component,
        Integer line,
        String message
    ) {
        public SonarIssueItem {
            key = Objects.requireNonNullElse(key, "");
            rule = Objects.requireNonNullElse(rule, "");
            severity = Objects.requireNonNullElse(severity, "");
            component = Objects.requireNonNullElse(component, "");
            message = Objects.requireNonNullElse(message, "");
        }
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SonarIssuesSearchResponse(
        int total,
        int p,
        int ps,
        List<SonarIssueItem> issues
    ) {
        public SonarIssuesSearchResponse {
            issues = List.copyOf(Objects.requireNonNullElse(issues, List.of()));
        }
    }
}
