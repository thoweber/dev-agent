package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reflection-registered JSON DTOs for GitHub REST v3 and GraphQL v4 APIs.
 */
@RegisterForReflection
public final class GitHubDtos {

    private GitHubDtos() {}

    @RegisterForReflection
    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CreatePullRequestRequest(
        String title,
        String body,
        String head,
        String base,
        boolean draft
    ) {
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AddLabelsRequest(List<String> labels) {
        public AddLabelsRequest {
            labels = List.copyOf(Objects.requireNonNullElse(labels, List.of()));
        }
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PullRequestHeadDto(String ref, String sha) {
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PullRequestResponse(
        long number,
        @JsonProperty("node_id") String nodeId,
        @JsonProperty("html_url") String htmlUrl,
        boolean draft,
        PullRequestHeadDto head
    ) {
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CheckRunItem(
        long id,
        String name,
        String status,
        String conclusion,
        @JsonProperty("details_url") String detailsUrl
    ) {
        public CheckRunItem {
            name = Objects.requireNonNullElse(name, "");
            status = Objects.requireNonNullElse(status, "");
            conclusion = Objects.requireNonNullElse(conclusion, "");
            detailsUrl = Objects.requireNonNullElse(detailsUrl, "");
        }
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CheckRunsResponse(
        @JsonProperty("total_count") int totalCount,
        @JsonProperty("check_runs") List<CheckRunItem> checkRuns
    ) {
        public CheckRunsResponse {
            checkRuns = List.copyOf(Objects.requireNonNullElse(checkRuns, List.of()));
        }
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CommitStatusResponse(
        String state,
        String context,
        String description
    ) {
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UserDto(String login, String type) {
        public UserDto {
            login = Objects.requireNonNullElse(login, "");
            type = Objects.requireNonNullElse(type, "");
        }
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IssueCommentResponse(
        long id,
        UserDto user,
        String body,
        @JsonProperty("updated_at") String updatedAt
    ) {
        public IssueCommentResponse {
            user = Objects.requireNonNullElseGet(user, () -> new UserDto("", ""));
            body = Objects.requireNonNullElse(body, "");
            updatedAt = Objects.requireNonNullElse(updatedAt, "");
        }
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GraphQlRequest(
        String query,
        Map<String, Object> variables
    ) {
        public GraphQlRequest {
            variables = Map.copyOf(Objects.requireNonNullElse(variables, Map.of()));
        }
    }
}
