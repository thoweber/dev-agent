package guru.thomasweber.devagent.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Ephemeral candidate-snapshot and Git diff computation helper for {@link GitWorktreeService}.
 */
final class GitSnapshotDiffer {

    private static final Duration GIT_TIMEOUT = Duration.ofSeconds(30);
    private static final String GIT_STATUS = "status";
    private static final String GIT_PORCELAIN = "--porcelain";
    private static final String GIT_REV_PARSE = "rev-parse";

    private final SubprocessExecutor subprocessExecutor;

    GitSnapshotDiffer(SubprocessExecutor subprocessExecutor) {
        this.subprocessExecutor = subprocessExecutor;
    }

    String resolveHeadCommit(Path repoRoot) {
        ProcessResult result = subprocessExecutor.execute(List.of("git", GIT_REV_PARSE, "HEAD"), repoRoot, GIT_TIMEOUT);
        if (!result.isSuccess() || result.stdOut().isBlank()) {
            throw new WorkspaceException("Failed to resolve HEAD commit in " + repoRoot + ": " + result.stdErr());
        }
        return result.stdOut().trim();
    }

    String createCandidateSnapshot(Path worktreePath) {
        String head = resolveHeadCommit(worktreePath);
        ProcessResult status = subprocessExecutor.execute(
            List.of("git", GIT_STATUS, GIT_PORCELAIN),
            worktreePath,
            GIT_TIMEOUT
        );
        if (!status.isSuccess() || status.stdOut().isBlank()) {
            return head;
        }
        Optional<Path> tempIndexOpt = resolveSnapshotIndexPath(worktreePath);
        if (tempIndexOpt.isEmpty()) {
            return head;
        }
        return buildSnapshotCommit(worktreePath, head, tempIndexOpt.get());
    }

    private String buildSnapshotCommit(Path worktreePath, String head, Path tempIndex) {
        try {
            Map<String, String> indexEnv = Map.of("GIT_INDEX_FILE", tempIndex.toAbsolutePath().toString());
            if (!runOk(List.of("git", "read-tree", head), worktreePath, indexEnv)
                || !runOk(List.of("git", "add", "-A"), worktreePath, indexEnv)) {
                return head;
            }
            ProcessResult writeTree = subprocessExecutor.execute(
                List.of("git", "write-tree"), worktreePath, GIT_TIMEOUT, indexEnv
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

    private boolean runOk(List<String> command, Path worktreePath, Map<String, String> env) {
        return subprocessExecutor.execute(command, worktreePath, GIT_TIMEOUT, env).isSuccess();
    }

    private Optional<Path> resolveSnapshotIndexPath(Path worktreePath) {
        ProcessResult gitDirResult = subprocessExecutor.execute(
            List.of("git", GIT_REV_PARSE, "--git-dir"),
            worktreePath,
            GIT_TIMEOUT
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

    String computeDiffBetween(Path worktreePath, String fromSha, String toSha) {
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

    List<String> listChangedFilesBetween(Path worktreePath, String fromSha, String toSha) {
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

    String computeDiffAgainstBase(Path worktreePath, String baseRef) {
        validateCommitRef(baseRef, "diff base");
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "diff", baseRef.trim()),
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

    private static void validateCommitRef(String ref, String label) {
        String trimmed = ref.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("-")) {
            throw new SecurityException("Invalid or unsafe git " + label + " ref: " + ref);
        }
    }

    private void appendUntrackedDiffs(Path worktreePath, StringBuilder diff) {
        ProcessResult untracked = subprocessExecutor.execute(
            List.of("git", "ls-files", "--others", "--exclude-standard"),
            worktreePath,
            GIT_TIMEOUT
        );
        if (!untracked.isSuccess() || untracked.stdOut().isBlank()) {
            return;
        }
        List<String> files = untracked.stdOut().lines()
            .map(String::trim)
            .filter(line -> !line.isEmpty())
            .filter(GitSnapshotDiffer::isDiffableUntrackedPath)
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
}
