package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

/**
 * Reference to a remote GitHub Pull Request and its GraphQL node identifier.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record PullRequestRef(
    long number,
    String nodeId,
    String url,
    String headBranch,
    String baseBranch,
    boolean draft
) {
    public static class PullRequestRefBuilder {
        private String nodeId = "";
        private String url = "";
        private String headBranch = "";
        private String baseBranch = "";
    }
}
