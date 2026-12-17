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
    BranchName headBranch,
    BranchName baseBranch,
    boolean draft
) {
    public static PullRequestRefBuilder builder() {
        return new PullRequestRefBuilder()
            .nodeId("")
            .url("")
            .headBranch(BranchName.of("main"))
            .baseBranch(BranchName.of("main"));
    }
}
