package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Objects;

import static java.util.Objects.nonNull;

/**
 * Metadata describing an allocated isolated Git worktree for a task execution run.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record WorktreeAllocation(
    String taskId,
    String branch,
    Path worktreePath,
    String baseCommit,
    @Nullable String checkpointStash,
    boolean hydrated
) {
    public WorktreeAllocation {
        if (nonNull(taskId)) {
            TaskId.of(taskId);
        }
        if (nonNull(branch) && !branch.isBlank()) {
            BranchName.of(branch);
        }
        baseCommit = Objects.requireNonNullElse(baseCommit, "");
    }
}
