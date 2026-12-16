package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.Objects;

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
    public PullRequestRef {
        nodeId = Objects.requireNonNullElse(nodeId, "");
        url = Objects.requireNonNullElse(url, "");
        headBranch = Objects.requireNonNullElse(headBranch, "");
        baseBranch = Objects.requireNonNullElse(baseBranch, "");
    }
}
