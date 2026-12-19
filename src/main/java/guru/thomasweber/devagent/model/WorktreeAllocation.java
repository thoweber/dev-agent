package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * Metadata describing an allocated isolated Git worktree for a task execution run.
 */
@RegisterForReflection
@Getter
@Accessors(fluent = true)
@EqualsAndHashCode
@ToString
@Builder(toBuilder = true)
public final class WorktreeAllocation {

    private final TaskId taskId;
    private final BranchName branch;
    private final Path worktreePath;
    private final @Nullable CommitSha baseCommit;
    private final String checkpointStash;
    private final boolean hydrated;

    @SuppressWarnings("java:S1144")
    private WorktreeAllocation(
        TaskId taskId,
        BranchName branch,
        Path worktreePath,
        @Nullable CommitSha baseCommit,
        String checkpointStash,
        boolean hydrated
    ) {
        this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
        this.branch = Objects.requireNonNull(branch, "branch must not be null");
        this.worktreePath = Objects.requireNonNull(worktreePath, "worktreePath must not be null");
        this.baseCommit = baseCommit;
        this.checkpointStash = checkpointStash;
        this.hydrated = hydrated;
    }

    public Optional<CommitSha> baseCommit() {
        return Optional.ofNullable(baseCommit);
    }

    public static WorktreeAllocationBuilder builder() {
        return new WorktreeAllocationBuilder()
            .worktreePath(Path.of("."))
            .checkpointStash("");
    }
}
