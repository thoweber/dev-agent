package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.BranchName;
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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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

    @Inject
    public GitWorktreeService(SubprocessExecutor subprocessExecutor, GitExcludeManager gitExcludeManager) {
        this.subprocessExecutor = subprocessExecutor;
        this.gitExcludeManager = gitExcludeManager;
        this.secretFilter = new SecretRedactionFilter();
    }

    public GitWorktreeService() {
        this(new SubprocessExecutor(), new GitExcludeManager());
    }

    public boolean isGitRepository(Path dir) {
        Objects.requireNonNull(dir, "dir must not be null");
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
        return allocateWorktree(repoRoot, TaskId.of(taskId), storySlug, isolation, targetDir);
    }

    public WorktreeAllocation allocateWorktree(
        Path repoRoot,
        TaskId taskId,
        String storySlug,
        DevAgentConfig.IsolationConfig isolation,
        String targetDir
    ) {
        WorktreeLayout layout = WorktreeLayout.forRoot(repoRoot);
        Path canonicalRoot = layout.repoRoot();
        gitExcludeManager.ensureExcluded(canonicalRoot, targetDir);

        Path worktreeDir = layout.worktreeDir(taskId);

        String baseCommit = resolveHeadCommit(canonicalRoot);
        String template = isolation.branchTemplate();
        String branchName = BranchName.render(template, taskId, storySlug).value();

        createOrAttachWorktree(canonicalRoot, worktreeDir, branchName, baseCommit);

        Optional<String> stashOpt = Optional.empty();
        if (isolation.autoStashUncommitted()) {
            stashOpt = hydrateUncommittedChanges(canonicalRoot, worktreeDir);
        }

        LOG.debugf(
            "Allocated worktree taskId=%s branch=%s baseCommit=%s hydrated=%s",
            taskId.value(),
            branchName,
            baseCommit,
            stashOpt.isPresent()
        );
        return WorktreeAllocation.builder()
            .taskId(taskId.value())
            .branch(branchName)
            .worktreePath(worktreeDir)
            .baseCommit(baseCommit)
            .checkpointStash(stashOpt.orElse(null))
            .hydrated(stashOpt.isPresent())
            .build();
    }

    public boolean commitChanges(Path worktreePath, String message) {
        if (Objects.toString(message, "").isBlank()) {
            throw new IllegalArgumentException("Commit message must not be null or blank");
        }
        ProcessResult status = subprocessExecutor.execute(List.of("git", GIT_STATUS, GIT_PORCELAIN), worktreePath, GIT_TIMEOUT);
        if (!status.isSuccess()) {
            throw new WorkspaceException("Failed to inspect worktree git status: " + status.stdErr());
        }
        if (status.stdOut().isBlank()) {
            return false;
        }
        ProcessResult add = subprocessExecutor.execute(List.of("git", "add", "-A"), worktreePath, GIT_TIMEOUT);
        if (!add.isSuccess()) {
            throw new WorkspaceException("Failed to stage worktree changes: " + add.stdErr());
        }
        ProcessResult commit = subprocessExecutor.execute(List.of("git", "commit", "-m", message), worktreePath, GIT_TIMEOUT);
        if (!commit.isSuccess()) {
            throw new WorkspaceException("Failed to commit worktree changes: " + commit.stdErr());
        }
        return true;
    }

    public void resetToBase(Path worktreePath, String baseCommit) {
        resetToBase(worktreePath, baseCommit, TargetDir.DEFAULT_VALUE);
    }

    public void resetToBase(Path worktreePath, String baseCommit, String targetDir) {
        String safeCandidate = Objects.toString(baseCommit, "").trim();
        if (safeCandidate.isEmpty() || safeCandidate.startsWith("-")) {
            throw new SecurityException("Invalid or unsafe base commit ref: " + baseCommit);
        }
        String safeCommit = safeCandidate;
        ProcessResult reset = subprocessExecutor.execute(List.of("git", "reset", "--hard", safeCommit), worktreePath, GIT_TIMEOUT);
        if (!reset.isSuccess()) {
            throw new WorkspaceException("Failed to reset worktree to " + safeCommit + ": " + reset.stdErr());
        }
        String effectiveTarget = TargetDir.of(targetDir).value();
        ProcessResult clean = subprocessExecutor.execute(
            List.of("git", "clean", "-fd", "-e", "state.json", "-e", "worker.log", "-e", effectiveTarget, "-e", ".cache-agent"),
            worktreePath,
            GIT_TIMEOUT
        );
        if (!clean.isSuccess()) {
            throw new WorkspaceException("Failed to clean worktree untracked files: " + clean.stdErr());
        }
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
            ProcessResult branchDelete = subprocessExecutor.execute(
                List.of("git", "branch", "-D", safeBranch),
                canonicalRoot,
                GIT_TIMEOUT
            );
            if (!branchDelete.isSuccess()) {
                throw new WorkspaceException("Failed to delete branch " + safeBranch + ": " + branchDelete.stdErr());
            }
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
        Objects.requireNonNull(repoRoot, "repoRoot must not be null");
        String safeRemote = Objects.toString(remoteName, "").trim();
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
        return resolveHeadCommit(worktreePath);
    }

    public String createCandidateSnapshot(Path worktreePath) {
        String head = resolveHeadCommit(worktreePath);
        ProcessResult status = Objects.requireNonNullElseGet(
            subprocessExecutor.execute(
                List.of("git", GIT_STATUS, GIT_PORCELAIN),
                worktreePath,
                GIT_TIMEOUT
            ),
            GitWorktreeService::emptyFailureResult
        );
        if (!status.isSuccess() || status.stdOut().isBlank()) {
            return head;
        }
        Optional<Path> tempIndexOpt = resolveSnapshotIndexPath(worktreePath);
        if (tempIndexOpt.isEmpty()) {
            return head;
        }
        Path tempIndex = tempIndexOpt.get();
        try {
            Map<String, String> indexEnv = Map.of("GIT_INDEX_FILE", tempIndex.toAbsolutePath().toString());
            ProcessResult readTree = subprocessExecutor.execute(
                List.of("git", "read-tree", head),
                worktreePath,
                GIT_TIMEOUT,
                indexEnv
            );
            if (!readTree.isSuccess()) {
                return head;
            }
            ProcessResult addAll = subprocessExecutor.execute(
                List.of("git", "add", "-A"),
                worktreePath,
                GIT_TIMEOUT,
                indexEnv
            );
            if (!addAll.isSuccess()) {
                return head;
            }
            ProcessResult writeTree = subprocessExecutor.execute(
                List.of("git", "write-tree"),
                worktreePath,
                GIT_TIMEOUT,
                indexEnv
            );
            if (!writeTree.isSuccess() || writeTree.stdOut().isBlank()) {
                return head;
            }
            String treeSha = writeTree.stdOut().trim();
            Map<String, String> commitEnv = Map.of(
                "GIT_AUTHOR_NAME", "dev-agent",
                "GIT_AUTHOR_EMAIL", "dev-agent@local",
                "GIT_COMMITTER_NAME", "dev-agent",
                "GIT_COMMITTER_EMAIL", "dev-agent@local"
            );
            ProcessResult commitTree = subprocessExecutor.execute(
                List.of("git", "commit-tree", treeSha, "-p", head, "-m", "dev-agent candidate snapshot"),
                worktreePath,
                GIT_TIMEOUT,
                commitEnv
            );
            if (commitTree.isSuccess() && !commitTree.stdOut().isBlank()) {
                return commitTree.stdOut().trim();
            }
            return head;
        } catch (RuntimeException _) {
            return head;
        } finally {
            try {
                Files.deleteIfExists(tempIndex);
            } catch (IOException _) {
                // Best-effort cleanup of ephemeral index file
            }
        }
    }

    private Optional<Path> resolveSnapshotIndexPath(Path worktreePath) {
        ProcessResult gitDirResult = Objects.requireNonNullElseGet(
            subprocessExecutor.execute(
                List.of("git", GIT_REV_PARSE, "--git-dir"),
                worktreePath,
                GIT_TIMEOUT
            ),
            GitWorktreeService::emptyFailureResult
        );
        if (!gitDirResult.isSuccess() || gitDirResult.stdOut().isBlank()) {
            return Optional.empty();
        }
        Path gitDir = Path.of(gitDirResult.stdOut().trim());
        if (!gitDir.isAbsolute()) {
            gitDir = worktreePath.resolve(gitDir);
        }
        return Optional.of(gitDir.normalize().resolve("dev-agent-snapshot-" + UUID.randomUUID() + ".idx"));
    }

    public String computeDiffBetween(Path worktreePath, String fromSha, String toSha) {
        validateCommitRef(fromSha, "fromSha");
        validateCommitRef(toSha, "toSha");
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "diff", fromSha.trim() + ".." + toSha.trim()),
            worktreePath,
            GIT_TIMEOUT
        );
        if (!result.isSuccess()) {
            return "";
        }
        return result.stdOut();
    }

    public List<String> listChangedFilesBetween(Path worktreePath, String fromSha, String toSha) {
        validateCommitRef(fromSha, "fromSha");
        validateCommitRef(toSha, "toSha");
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "diff", "--name-only", fromSha.trim() + ".." + toSha.trim()),
            worktreePath,
            GIT_TIMEOUT
        );
        if (!result.isSuccess() || result.stdOut().isBlank()) {
            return List.of();
        }
        return result.stdOut().lines()
            .map(String::trim)
            .filter(line -> !line.isEmpty())
            .toList();
    }

    private static void validateCommitRef(String ref, String label) {
        String trimmed = Objects.toString(ref, "").trim();
        if (trimmed.isEmpty() || trimmed.startsWith("-")) {
            throw new SecurityException("Invalid or unsafe git " + label + " ref: " + ref);
        }
    }

    public String computeDiffAgainstBase(Path worktreePath, String baseRef) {
        String trimmed = Objects.toString(baseRef, "").trim();
        if (trimmed.isEmpty() || trimmed.startsWith("-")) {
            throw new SecurityException("Invalid or unsafe git diff base ref: " + baseRef);
        }
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "diff", trimmed),
            worktreePath,
            GIT_TIMEOUT
        );
        StringBuilder diff = new StringBuilder();
        if (result.isSuccess() && !result.stdOut().isBlank()) {
            diff.append(result.stdOut());
        }
        appendUntrackedDiffs(worktreePath, diff);
        return diff.toString();
    }

    private void appendUntrackedDiffs(Path worktreePath, StringBuilder diff) {
        ProcessResult untracked = Objects.requireNonNullElseGet(
            subprocessExecutor.execute(
                List.of("git", "ls-files", "--others", "--exclude-standard"),
                worktreePath,
                GIT_TIMEOUT
            ),
            GitWorktreeService::emptyFailureResult
        );
        if (!untracked.isSuccess() || untracked.stdOut().isBlank()) {
            return;
        }
        List<String> files = untracked.stdOut().lines()
            .map(String::trim)
            .filter(line -> !line.isEmpty())
            .filter(GitWorktreeService::isDiffableUntrackedPath)
            .limit(20)
            .toList();
        for (String relative : files) {
            Path resolved = worktreePath.resolve(relative).normalize();
            if (!resolved.startsWith(worktreePath.normalize()) || Files.isSymbolicLink(resolved)) {
                continue;
            }
            ProcessResult noIndex = subprocessExecutor.execute(
                List.of("git", "diff", "--no-index", "--", "/dev/null", relative),
                worktreePath,
                GIT_TIMEOUT
            );
            if (!noIndex.stdOut().isBlank()) {
                if (!diff.isEmpty() && diff.charAt(diff.length() - 1) != '\n') {
                    diff.append('\n');
                }
                diff.append(noIndex.stdOut());
            }
        }
    }

    private static ProcessResult emptyFailureResult() {
        return ProcessResult.builder().exitCode(-1).build();
    }

    private static boolean isDiffableUntrackedPath(String relative) {
        if (relative.startsWith("-") || relative.contains("..")) {
            return false;
        }
        return !relative.equals("state.json")
            && !relative.equals("worker.log")
            && !relative.startsWith(".cache-agent/")
            && !relative.equals(".cache-agent")
            && !relative.startsWith("target-agent/")
            && !relative.equals("target-agent");
    }

    private String resolveHeadCommit(Path repoRoot) {
        ProcessResult result = subprocessExecutor.execute(List.of("git", GIT_REV_PARSE, "HEAD"), repoRoot, GIT_TIMEOUT);
        if (!result.isSuccess() || result.stdOut().isBlank()) {
            throw new WorkspaceException("Failed to resolve HEAD commit in " + repoRoot + ": " + result.stdErr());
        }
        return result.stdOut().trim();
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

        ProcessResult addResult = subprocessExecutor.execute(cmd, repoRoot, GIT_TIMEOUT);
        if (!addResult.isSuccess()) {
            throw new WorkspaceException("Failed to allocate git worktree at " + worktreeDir + ": " + addResult.stdErr());
        }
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
        ProcessResult apply = subprocessExecutor.execute(List.of("git", "stash", "apply", stashSha), worktreeDir, GIT_TIMEOUT);
        if (!apply.isSuccess()) {
            throw new WorkspaceException("Failed to hydrate uncommitted changes into worktree: " + apply.stdErr());
        }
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
