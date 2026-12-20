package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.WorkerProcess;
import guru.thomasweber.devagent.model.WorktreeState;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.io.UncheckedIOException;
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

    public List<String> findOrphans(Path repoRoot) {
        return scan(repoRoot, false);
    }

    public List<String> pruneOrphans(Path repoRoot) {
        return scan(repoRoot, true);
    }

    private List<String> scan(Path repoRoot, boolean applyFix) {
        WorktreeLayout layout = WorktreeLayout.forRoot(repoRoot);
        Path worktreesRoot = layout.worktreesRoot();
        WorktreeLayout.validateNoSymlinks(layout.repoRoot(), worktreesRoot);
        if (!Files.isDirectory(worktreesRoot, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }

        List<String> orphans = new ArrayList<>();
        try (Stream<Path> entries = Files.list(worktreesRoot)) {
            for (Path candidate : entries.toList()) {
                inspectCandidate(repoRoot, layout, candidate, applyFix).ifPresent(orphans::add);
            }
        } catch (IOException ex) {
            String message = orphans.isEmpty()
                ? "Failed to scan or prune worktrees directory " + worktreesRoot
                : "Failed after pruning " + String.join(", ", orphans) + " in " + worktreesRoot;
            throw new UncheckedIOException(message, ex);
        } finally {
            if (applyFix && !orphans.isEmpty()) {
                runGitWorktreePrune(repoRoot);
            }
        }

        if (applyFix && orphans.isEmpty() && hasGitWorktreeMetadata(layout.repoRoot())) {
            runGitWorktreePrune(repoRoot);
        }
        return List.copyOf(orphans);
    }

    private void runGitWorktreePrune(Path repoRoot) {
        ProcessResult result = subprocessExecutor.execute(List.of("git", "worktree", "prune"), repoRoot, GIT_PRUNE_TIMEOUT);
        if (nonNull(result) && !result.isSuccess()) {
            String detail = result.stdErr().isBlank() ? "exit code " + result.exitCode() : result.stdErr().strip();
            throw new IllegalStateException("git worktree prune failed: " + detail);
        }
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

    private Optional<String> inspectCandidate(Path repoRoot, WorktreeLayout layout, Path candidate, boolean applyFix) throws IOException {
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
        return Optional.of(taskId.value());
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
