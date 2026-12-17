package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.PullRequestRef;

/**
 * Object Mother factory providing canonical fixtures for {@link PullRequestRef}.
 */
public final class PullRequestRefMother {

    private PullRequestRefMother() {}

    public static PullRequestRef.PullRequestRefBuilder builder(long number) {
        return PullRequestRef.builder()
            .number(number)
            .nodeId("PR_kwDO" + number)
            .url("https://github.com/thoweber/dev-agent/pull/" + number)
            .headBranch(BranchName.of("feature/TASK-" + number + "-demo"))
            .baseBranch(BranchName.of("main"))
            .draft(true);
    }

    public static PullRequestRef draft(long number) {
        return builder(number).draft(true).build();
    }

    public static PullRequestRef ready(long number) {
        return builder(number).draft(false).build();
    }
}
