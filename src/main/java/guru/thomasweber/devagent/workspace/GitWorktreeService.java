package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Manages dedicated Git worktrees under {@code .git/dev-agent-worktrees/<task-id>/},
 * ephemeral working-tree hydration, rollback checkpoints, and worktree cleanup.
 */
@ApplicationScoped
public class GitWorktreeService {

    private static final Logger LOG = Logger.getLogger(GitWorktreeService.class);
    private static final Duration GIT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration GIT_PUSH_TIMEOUT = Duration.ofSeconds(60);
    private static final String SUBCOMMAND_WORKTREE = "worktree";
    private static final String GIT_STATUS = "status";
    private static final String GIT_PORCELAIN = "--porcelain";
    private static final String GIT_REV_PARSE = "rev-parse";

    private final SubprocessExecutor subprocessExecutor;
    private final GitExcludeManager gitExcludeManager;
    private final SecretRedactionFilter secretFilter;
    private final GitSnapshotDiffer snapshotDiffHelper;

    @Inject
    public GitWorktreeService(SubprocessExecutor subprocessExecutor, GitExcludeManager gitExcludeManager) {
        this.subprocessExecutor = subprocessExecutor;
        this.gitExcludeManager = gitExcludeManager;
        this.secretFilter = new SecretRedactionFilter();
        this.snapshotDiffHelper = new GitSnapshotDiffer(subprocessExecutor);
    }

    public GitWorktreeService() {
        this(new SubprocessExecutor(), new GitExcludeManager());
    }

    public boolean isGitRepository(Path dir) {
        if (!Files.isDirectory(dir)) {
            return false;
        }
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", GIT_REV_PARSE, "--is-inside-work-tree"),
            dir,
            Duration.ofSeconds(5)
        );
        return result.isSuccess() && "true".equalsIgnoreCase(result.stdOut().trim());
    }

    public WorktreeAllocation allocateWorktree(
        Path repoRoot,
        String taskId,
        String storySlug,
        DevAgentConfig.IsolationConfig isolation,
        String targetDir
    ) {
        return allocateWorktree(repoRoot, TaskId.of(taskId), storySlug, isolation, TargetDir.of(targetDir));
    }

    public WorktreeAllocation allocateWorktree(
        Path repoRoot,
        TaskId taskId,
        String storySlug,
        DevAgentConfig.IsolationConfig isolation,
        TargetDir targetDir
    ) {
        WorktreeLayout layout = WorktreeLayout.forRoot(repoRoot);
        Path canonicalRoot = layout.repoRoot();
        gitExcludeManager.ensureExcluded(canonicalRoot, targetDir);

        Path worktreeDir = layout.worktreeDir(taskId);
        String baseCommit = snapshotDiffHelper.resolveHeadCommit(canonicalRoot);
        BranchName branchName = BranchName.render(isolation.branchTemplate(), taskId, storySlug);

        createOrAttachWorktree(canonicalRoot, worktreeDir, branchName.value(), baseCommit);

        Optional<String> stashOpt = Optional.empty();
        if (isolation.autoStashUncommitted()) {
            stashOpt = hydrateUncommittedChanges(canonicalRoot, worktreeDir);
        }

        LOG.debugf(
            "Allocated worktree taskId=%s branch=%s baseCommit=%s hydrated=%s",
            taskId.value(),
            branchName.value(),
            baseCommit,
            stashOpt.isPresent()
        );
        return WorktreeAllocation.builder()
            .taskId(taskId)
            .branch(branchName)
            .worktreePath(worktreeDir)
            .baseCommit(CommitSha.of(baseCommit))
            .checkpointStash(stashOpt.orElse(""))
            .hydrated(stashOpt.isPresent())
            .build();
    }

    public boolean commitChanges(Path worktreePath, String message) {
        if (Objects.toString(message, "").isBlank()) {
            throw new IllegalArgumentException("Commit message must not be null or blank");
        }
        ProcessResult status = executeChecked(
            List.of("git", GIT_STATUS, GIT_PORCELAIN),
            worktreePath,
            "Failed to inspect worktree git status"
        );
        if (status.stdOut().isBlank()) {
            return false;
        }
        executeChecked(List.of("git", "add", "-A"), worktreePath, "Failed to stage worktree changes");
        executeChecked(List.of("git", "commit", "-m", message), worktreePath, "Failed to commit worktree changes");
        return true;
    }

    public void resetToBase(Path worktreePath, String baseCommit) {
        resetToBase(worktreePath, baseCommit, TargetDir.DEFAULT_VALUE);
    }

    public void resetToBase(Path worktreePath, String baseCommit, String targetDir) {
        String safeCommit = Objects.toString(baseCommit, "").trim();
        if (safeCommit.isEmpty() || safeCommit.startsWith("-")) {
            throw new SecurityException("Invalid or unsafe base commit ref: " + baseCommit);
        }
        executeChecked(List.of("git", "reset", "--hard", safeCommit), worktreePath, "Failed to reset worktree to " + safeCommit);
        String effectiveTarget = TargetDir.of(targetDir).value();
        executeChecked(
            List.of("git", "clean", "-fd", "-e", "state.json", "-e", "worker.log", "-e", effectiveTarget, "-e", ".cache-agent"),
            worktreePath,
            "Failed to clean worktree untracked files"
        );
    }

    public void removeWorktree(Path repoRoot, String taskId, boolean deleteBranch, String branchName) {
        removeWorktree(repoRoot, TaskId.of(taskId), deleteBranch, branchName);
    }

    public void removeWorktree(Path repoRoot, TaskId taskId, boolean deleteBranch, String branchName) {
        WorktreeLayout layout = WorktreeLayout.forRoot(repoRoot);
        Path canonicalRoot = layout.repoRoot();
        Path worktreeDir = layout.worktreeDir(taskId);

        if (Files.exists(worktreeDir)) {
            subprocessExecutor.execute(
                List.of("git", SUBCOMMAND_WORKTREE, "remove", "--force", worktreeDir.toString()),
                canonicalRoot,
                GIT_TIMEOUT
            );
            deleteDirectoryQuietly(worktreeDir);
        }
        subprocessExecutor.execute(List.of("git", SUBCOMMAND_WORKTREE, "prune"), canonicalRoot, GIT_TIMEOUT);

        if (deleteBranch && !Objects.toString(branchName, "").isBlank()) {
            String safeBranch = BranchName.of(branchName).value();
            executeChecked(List.of("git", "branch", "-D", safeBranch), canonicalRoot, "Failed to delete branch " + safeBranch);
        }
    }

    public List<String> listWorktreeTaskIds(Path repoRoot) {
        Path worktreesRoot = WorktreeLayout.forRoot(repoRoot).worktreesRoot();
        if (!Files.isDirectory(worktreesRoot)) {
            return List.of();
        }
        try (Stream<Path> entries = Files.list(worktreesRoot)) {
            return entries
                .filter(Files::isDirectory)
                .map(path -> path.getFileName().toString())
                .sorted()
                .toList();
        } catch (IOException e) {
            throw new WorkspaceException("Failed to list worktrees under " + worktreesRoot, e);
        }
    }

    public boolean hasRemote(Path repoRoot, String remoteName) {
        String safeRemote = remoteName.trim();
        if (safeRemote.isEmpty() || safeRemote.startsWith("-")) {
            throw new SecurityException("Invalid or unsafe git remote name: " + remoteName);
        }
        if (!Files.isDirectory(repoRoot)) {
            return false;
        }
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "remote", "get-url", safeRemote),
            repoRoot,
            Duration.ofSeconds(5)
        );
        return result.isSuccess() && !result.stdOut().isBlank();
    }

    public void pushBranch(Path worktreePath, String branchName) {
        String safeBranch = BranchName.of(branchName).value();
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "push", "-u", "origin", safeBranch),
            worktreePath,
            GIT_PUSH_TIMEOUT
        );
        if (!result.isSuccess()) {
            String scrubbedErr = secretFilter.sanitize(result.stdErr()).value();
            throw new WorkspaceException("Failed to push branch " + safeBranch + ": " + scrubbedErr);
        }
    }

    public String resolveCurrentCommit(Path worktreePath) {
        return snapshotDiffHelper.resolveHeadCommit(worktreePath);
    }

    public String createCandidateSnapshot(Path worktreePath) {
        return snapshotDiffHelper.createCandidateSnapshot(worktreePath);
    }

    public String computeDiffBetween(Path worktreePath, String fromSha, String toSha) {
        return snapshotDiffHelper.computeDiffBetween(worktreePath, fromSha, toSha);
    }

    public List<String> listChangedFilesBetween(Path worktreePath, String fromSha, String toSha) {
        return snapshotDiffHelper.listChangedFilesBetween(worktreePath, fromSha, toSha);
    }

    public String computeDiffAgainstBase(Path worktreePath, String baseRef) {
        return snapshotDiffHelper.computeDiffAgainstBase(worktreePath, baseRef);
    }

    private ProcessResult executeChecked(List<String> command, Path workingDir, String errorPrefix) {
        ProcessResult result = subprocessExecutor.execute(command, workingDir, GIT_TIMEOUT);
        if (!result.isSuccess()) {
            throw new WorkspaceException(errorPrefix + ": " + result.stdErr());
        }
        return result;
    }

    private void createOrAttachWorktree(Path repoRoot, Path worktreeDir, String branchName, String baseCommit) {
        try {
            Files.createDirectories(worktreeDir.getParent());
        } catch (IOException e) {
            throw new WorkspaceException("Failed to create worktrees parent directory", e);
        }

        subprocessExecutor.execute(List.of("git", SUBCOMMAND_WORKTREE, "prune"), repoRoot, GIT_TIMEOUT);

        ProcessResult branchCheck = subprocessExecutor.execute(
            List.of("git", "show-ref", "--verify", "--quiet", "refs/heads/" + branchName),
            repoRoot,
            GIT_TIMEOUT
        );

        List<String> cmd;
        if (branchCheck.isSuccess()) {
            cmd = List.of("git", SUBCOMMAND_WORKTREE, "add", worktreeDir.toString(), branchName);
        } else {
            cmd = List.of("git", SUBCOMMAND_WORKTREE, "add", "-b", branchName, worktreeDir.toString(), baseCommit);
        }

        executeChecked(cmd, repoRoot, "Failed to allocate git worktree at " + worktreeDir);
    }

    private Optional<String> hydrateUncommittedChanges(Path repoRoot, Path worktreeDir) {
        ProcessResult status = subprocessExecutor.execute(List.of("git", GIT_STATUS, GIT_PORCELAIN), repoRoot, GIT_TIMEOUT);
        if (!status.isSuccess() || status.stdOut().isBlank()) {
            return Optional.empty();
        }
        ProcessResult stashCreate = subprocessExecutor.execute(List.of("git", "stash", "create"), repoRoot, GIT_TIMEOUT);
        if (!stashCreate.isSuccess() || stashCreate.stdOut().isBlank()) {
            return Optional.empty();
        }
        String stashSha = stashCreate.stdOut().trim();
        executeChecked(
            List.of("git", "stash", "apply", stashSha),
            worktreeDir,
            "Failed to hydrate uncommitted changes into worktree"
        );
        return Optional.of(stashSha);
    }

    private void deleteDirectoryQuietly(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            throw new WorkspaceException("Failed to remove residual worktree directory: " + dir, e);
        }
    }
}
