package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.WorkerProcess;
import guru.thomasweber.devagent.model.WorktreeState;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Detects and optionally prunes terminal orphaned worktree directories under
 * {@code .git/dev-agent-worktrees/<taskId>/} while strictly preserving live workers,
 * resumable non-terminal tasks, uninitialized directories missing {@code state.json},
 * and propagating symlink {@link SecurityException}s (ADR-003, ADR-004).
 */
@ApplicationScoped
@RegisterForReflection
public class OrphanWorktreePruner {

    private static final Logger LOG = Logger.getLogger(OrphanWorktreePruner.class);
    private static final Duration GIT_PRUNE_TIMEOUT = Duration.ofSeconds(10);

    private final StateSocketService socketService;
    private final SubprocessExecutor subprocessExecutor;

    @Inject
    public OrphanWorktreePruner(StateSocketService socketService, SubprocessExecutor subprocessExecutor) {
        this.socketService = socketService;
        this.subprocessExecutor = subprocessExecutor;
    }

    public List<TaskId> findOrphans(Path repoRoot) {
        return scan(repoRoot, false);
    }

    public List<TaskId> pruneOrphans(Path repoRoot) {
        return scan(repoRoot, true);
    }

    private List<TaskId> scan(Path repoRoot, boolean applyFix) {
        WorktreeLayout layout = WorktreeLayout.forRoot(repoRoot);
        Path worktreesRoot = layout.worktreesRoot();
        WorktreeLayout.validateNoSymlinks(layout.repoRoot(), worktreesRoot);
        if (!Files.isDirectory(worktreesRoot, LinkOption.NOFOLLOW_LINKS)) {
            if (applyFix && hasGitWorktreeMetadata(layout.repoRoot())) {
                runGitWorktreePrune(repoRoot, List.of());
            }
            return List.of();
        }

        List<TaskId> orphans = new ArrayList<>();
        RuntimeException primaryFailure = null;
        try (Stream<Path> entries = Files.list(worktreesRoot)) {
            for (Path candidate : entries.toList()) {
                inspectCandidate(repoRoot, layout, candidate, applyFix).ifPresent(orphans::add);
            }
        } catch (IOException ex) {
            String message = orphans.isEmpty()
                ? "Failed to scan or prune worktrees directory " + worktreesRoot
                : "Failed after pruning " + joinTaskIds(orphans) + " in " + worktreesRoot;
            primaryFailure = new OrphanPruneException(message, ex, orphans);
            throw primaryFailure;
        } catch (RuntimeException ex) {
            primaryFailure = ex;
            throw ex;
        } finally {
            if (applyFix && !orphans.isEmpty()) {
                runGitWorktreePruneSafely(repoRoot, orphans, primaryFailure);
            }
        }

        if (applyFix && orphans.isEmpty() && hasGitWorktreeMetadata(layout.repoRoot())) {
            runGitWorktreePrune(repoRoot, orphans);
        }
        return List.copyOf(orphans);
    }

    public static final class OrphanPruneException extends IllegalStateException {
        private final transient List<TaskId> prunedWorktrees;

        OrphanPruneException(String message, List<TaskId> prunedWorktrees) {
            super(message);
            this.prunedWorktrees = List.copyOf(prunedWorktrees);
        }

        OrphanPruneException(String message, Throwable cause, List<TaskId> prunedWorktrees) {
            super(message, cause);
            this.prunedWorktrees = List.copyOf(prunedWorktrees);
        }

        public List<TaskId> prunedWorktrees() {
            return prunedWorktrees;
        }
    }

    private void runGitWorktreePruneSafely(
        Path repoRoot,
        List<TaskId> prunedWorktrees,
        @Nullable RuntimeException primaryFailure
    ) {
        try {
            runGitWorktreePrune(repoRoot, prunedWorktrees);
        } catch (RuntimeException pruneFailure) {
            if (isNull(primaryFailure)) {
                throw pruneFailure;
            }
            primaryFailure.addSuppressed(pruneFailure);
        }
    }

    private void runGitWorktreePrune(Path repoRoot, List<TaskId> prunedWorktrees) {
        ProcessResult result = subprocessExecutor.execute(List.of("git", "worktree", "prune"), repoRoot, GIT_PRUNE_TIMEOUT);
        if (!result.isSuccess()) {
            String detail = result.stdErr().isBlank() ? "exit code " + result.exitCode() : result.stdErr().strip();
            throw new OrphanPruneException("git worktree prune failed: " + detail, prunedWorktrees);
        }
    }

    private static String joinTaskIds(List<TaskId> taskIds) {
        return taskIds.stream().map(TaskId::value).reduce((a, b) -> a + ", " + b).orElse("");
    }

    private static boolean hasGitWorktreeMetadata(Path repoRoot) {
        Path worktreesMeta = repoRoot.resolve(".git").resolve("worktrees");
        if (!Files.isDirectory(worktreesMeta, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (Stream<Path> entries = Files.list(worktreesMeta)) {
            return entries.findAny().isPresent();
        } catch (IOException _) {
            return true;
        }
    }

    private Optional<TaskId> inspectCandidate(Path repoRoot, WorktreeLayout layout, Path candidate, boolean applyFix) throws IOException {
        if (Files.isSymbolicLink(candidate)) {
            LOG.warnf("Skipping forbidden symlink in worktrees directory: %s", candidate);
            return Optional.empty();
        }
        if (!Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
            return Optional.empty();
        }
        Path fileName = candidate.getFileName();
        Optional<TaskId> validTaskId = isNull(fileName) ? Optional.empty() : parseTaskIdSafely(fileName.toString());
        if (validTaskId.isEmpty()) {
            LOG.warnf("Skipping invalid worktree directory name: %s", fileName);
            return Optional.empty();
        }
        TaskId taskId = validTaskId.get();
        if (!isOrphaned(repoRoot, taskId)) {
            return Optional.empty();
        }
        if (applyFix) {
            deleteRecursivelyNoFollow(layout.worktreeDir(taskId));
        }
        return Optional.of(taskId);
    }

    private boolean isOrphaned(Path repoRoot, TaskId taskId) {
        Optional<WorktreeState> stateOpt;
        try {
            stateOpt = socketService.readState(repoRoot, taskId);
        } catch (SecurityException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            LOG.warnf(ex, "Preserving worktree %s due to unreadable state.json", taskId);
            return false;
        }
        if (stateOpt.isEmpty()) {
            LOG.debugf("Preserving worktree %s without state.json (may still be initializing)", taskId);
            return false;
        }
        WorktreeState state = stateOpt.get();
        boolean processAlive = WorkerProcess.fromState(state).map(WorkerProcess::isAlive).orElse(false);
        if (processAlive) {
            return false;
        }
        // Preserve non-terminal dead-PID worktrees so `dev-agent resume` can recover them
        return state.status().isTerminal();
    }

    private static Optional<TaskId> parseTaskIdSafely(String rawName) {
        try {
            return Optional.of(TaskId.of(rawName));
        } catch (RuntimeException _) {
            return Optional.empty();
        }
    }

    private static void deleteRecursivelyNoFollow(Path directory) throws IOException {
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.walkFileTree(directory, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            @SuppressWarnings("java:S2589")
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                if (nonNull(exc)) {
                    throw exc;
                }
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
