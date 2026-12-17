package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.testutil.ProcessResultMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static java.util.Objects.nonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GitWorktreeServiceTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given initialized git repository with uncommitted changes - when allocateWorktree and removeWorktree called - then hydrates and cleans up while preserving branch")
    void givenGitRepoWithDirtyFiles_whenAllocateAndRemove_thenHydratesAndPreservesBranch() throws IOException {
        SubprocessExecutor executor = new SubprocessExecutor();
        initGitRepo(executor, tempDir);
        Files.writeString(tempDir.resolve("README.md"), "# initial\n");
        runGit(executor, tempDir, "add", "README.md");
        runGit(executor, tempDir, "commit", "-m", "initial commit");

        // Uncommitted modification in primary workspace
        Files.writeString(tempDir.resolve("README.md"), "# initial\n+uncommitted work\n");

        GitWorktreeService service = new GitWorktreeService(executor, new GitExcludeManager());
        assertThat(service.isGitRepository(tempDir)).isTrue();

        DevAgentConfig.IsolationConfig isolation = configLoader.loadFromYaml("").isolation();
        WorktreeAllocation allocation = service.allocateWorktree(tempDir, "TASK-410", "Add Metrics Dashboard!", isolation, "target-agent");

        assertThat(allocation.taskId()).isEqualTo(TaskId.of("TASK-410"));
        assertThat(allocation.branch()).isEqualTo(BranchName.of("feature/TASK-410-add-metrics-dashboard"));
        assertThat(allocation.worktreePath()).isDirectory();
        assertThat(allocation.hydrated()).isTrue();
        assertThat(allocation.checkpointStash()).isNotBlank();
        assertThat(Files.readString(allocation.worktreePath().resolve("README.md"))).contains("+uncommitted work");
        assertThat(service.listWorktreeTaskIds(tempDir)).containsExactly("TASK-410");

        // Commit inside worktree and remove worktree preserving branch
        Files.writeString(allocation.worktreePath().resolve("Feature.java"), "class Feature {}\n");
        assertThat(service.commitChanges(allocation.worktreePath(), "feat: add feature")).isTrue();
        assertThat(service.commitChanges(allocation.worktreePath(), "noop")).isFalse();

        service.removeWorktree(tempDir, "TASK-410", false, allocation.branch().value());
        assertThat(allocation.worktreePath()).doesNotExist();

        ProcessResult branchCheck = executor.execute(List.of("git", "branch", "--list", allocation.branch().value()), tempDir, Duration.ofSeconds(5));
        assertThat(branchCheck.stdOut()).contains(allocation.branch().value());
    }

    @Test
    @DisplayName("Given worktree with changes - when resetToBase and removeWorktree with deleteBranch called - then resets and deletes branch")
    void givenWorktreeWithChanges_whenResetAndRemoveWithDeleteBranch_thenDeletesBranch() throws IOException {
        SubprocessExecutor executor = new SubprocessExecutor();
        initGitRepo(executor, tempDir);
        Files.writeString(tempDir.resolve("Base.txt"), "base\n");
        runGit(executor, tempDir, "add", "Base.txt");
        runGit(executor, tempDir, "commit", "-m", "base");

        GitWorktreeService service = new GitWorktreeService(executor, new GitExcludeManager());
        DevAgentConfig.IsolationConfig isolation = configLoader.loadFromYaml("").isolation();
        WorktreeAllocation allocation = service.allocateWorktree(tempDir, "TASK-411", "Rollback Test", isolation, "target-agent");

        assertThat(allocation.hydrated()).isFalse();
        Files.writeString(allocation.worktreePath().resolve("Base.txt"), "mutated\n");
        Files.writeString(allocation.worktreePath().resolve("state.json"), "{}\n");

        service.resetToBase(allocation.worktreePath(), allocation.baseCommit().orElseThrow().value());
        assertThat(Files.readString(allocation.worktreePath().resolve("Base.txt"))).isEqualTo("base\n");
        assertThat(allocation.worktreePath().resolve("state.json")).isRegularFile();

        service.removeWorktree(tempDir, "TASK-411", true, allocation.branch().value());
        ProcessResult branchCheck = executor.execute(List.of("git", "branch", "--list", allocation.branch().value()), tempDir, Duration.ofSeconds(5));
        assertThat(branchCheck.stdOut().trim()).isEmpty();
    }

    @Test
    @DisplayName("Given invalid or traversal taskId - when allocateWorktree or removeWorktree called - then throws SecurityException")
    void givenInvalidTaskId_whenCalled_thenThrowsSecurityException() {
        GitWorktreeService service = new GitWorktreeService();
        DevAgentConfig.IsolationConfig isolation = configLoader.loadFromYaml("").isolation();

        assertThatThrownBy(() -> service.allocateWorktree(tempDir, "../escape", "slug", isolation, "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.removeWorktree(tempDir, "bad/id", false, "b"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.allocateWorktree(tempDir, "   ", "slug", isolation, "target-agent"))
            .isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given non-git directory or failing git rev-parse - when allocateWorktree called - then throws WorkspaceException")
    void givenFailingGitCommand_whenAllocateWorktree_thenThrowsWorkspaceException() {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        when(mocked.execute(eq(List.of("git", "rev-parse", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(128, "", "fatal: not a git repository"));

        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());
        DevAgentConfig.IsolationConfig isolation = configLoader.loadFromYaml("").isolation();

        assertThatThrownBy(() -> service.allocateWorktree(tempDir, "TASK-412", "story", isolation, "target-agent"))
            .isInstanceOf(WorkspaceException.class)
            .hasMessageContaining("Failed to resolve HEAD");
    }

    @Test
    @DisplayName("Given non-git or null directories - when isGitRepository or listWorktreeTaskIds called - then handles gracefully")
    void givenNonGitOrNullDirs_whenChecked_thenHandlesGracefully() {
        GitWorktreeService service = new GitWorktreeService();

        DevAgentConfig.IsolationConfig isolation = configLoader.loadFromYaml("").isolation();
        assertThatThrownBy(() -> service.isGitRepository(null)).isInstanceOf(NullPointerException.class);
        assertThat(service.isGitRepository(tempDir.resolve("missing"))).isFalse();
        assertThat(service.isGitRepository(tempDir)).isFalse();
        assertThat(service.listWorktreeTaskIds(tempDir)).isEmpty();
        assertThatThrownBy(() -> service.allocateWorktree(null, "TASK-1", "slug", isolation, "target-agent"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Given existing branch and long/blank slugs - when allocateWorktree called - then sanitizes slug and re-attaches existing branch")
    void givenExistingBranchAndEdgeSlugs_whenAllocateWorktree_thenReattachesAndSanitizes() throws IOException {
        SubprocessExecutor executor = new SubprocessExecutor();
        initGitRepo(executor, tempDir);
        Files.writeString(tempDir.resolve("App.java"), "class App {}\n");
        runGit(executor, tempDir, "add", "App.java");
        runGit(executor, tempDir, "commit", "-m", "init");

        GitWorktreeService service = new GitWorktreeService(executor, new GitExcludeManager());
        String longSlug = "This is a very long user story description that definitely exceeds forty eight characters in length!";
        WorktreeAllocation first = service.allocateWorktree(tempDir, "TASK-413", longSlug, configLoader.loadFromYaml("").isolation(), "target-agent");
        assertThat(first.branch().value()).startsWith("feature/TASK-413-");
        assertThat(first.branch().value().length()).isLessThanOrEqualTo("feature/TASK-413-".length() + 48);

        // Remove worktree keeping branch, then re-attach to existing branch
        service.removeWorktree(tempDir, "TASK-413", false, first.branch().value());
        DevAgentConfig.IsolationConfig noStash = configLoader.loadFromYaml("""
            agent:
              isolation:
                auto-stash-uncommitted: false
            """).isolation();
        WorktreeAllocation reattached = service.allocateWorktree(tempDir, "TASK-413", longSlug, noStash, "target-agent");
        assertThat(reattached.branch()).isEqualTo(first.branch());
        assertThat(reattached.hydrated()).isFalse();

        // Blank template mocked + punctuation-only and null slugs fall back to defaults
        DevAgentConfig.IsolationConfig blankTemplate = mock(DevAgentConfig.IsolationConfig.class);
        when(blankTemplate.branchTemplate()).thenReturn("   ");
        when(blankTemplate.autoStashUncommitted()).thenReturn(false);
        WorktreeAllocation fallbackSlug = service.allocateWorktree(tempDir, "TASK-414", "!!!", blankTemplate, "target-agent");
        assertThat(fallbackSlug.branch()).isEqualTo(BranchName.of("feature/TASK-414-task"));
        WorktreeAllocation blankSlug = service.allocateWorktree(tempDir, "TASK-415", "", noStash, "target-agent");
        assertThat(blankSlug.branch()).isEqualTo(BranchName.of("feature/TASK-415-task"));
    }

    @Test
    @DisplayName("Given symlinked worktrees directory - when allocateWorktree or removeWorktree called - then throws SecurityException")
    void givenSymlinkedWorktreesDir_whenCalled_thenThrowsSecurityException() throws IOException {
        Path externalDir = Files.createDirectories(tempDir.resolve("external"));
        Path repo = Files.createDirectories(tempDir.resolve("repo"));
        Files.createDirectories(repo.resolve(".git"));
        Files.createSymbolicLink(repo.resolve(".git/dev-agent-worktrees"), externalDir);

        GitWorktreeService service = new GitWorktreeService();
        DevAgentConfig.IsolationConfig isolation = configLoader.loadFromYaml("").isolation();
        assertThatThrownBy(() -> service.allocateWorktree(repo, "TASK-416", "slug", isolation, "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.removeWorktree(repo, "TASK-416", false, ""))
            .isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given failing git subprocesses across lifecycle methods - when invoked - then throws WorkspaceException")
    void givenFailingGitSubprocesses_whenInvoked_thenThrowsWorkspaceException() {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());

        when(mocked.execute(eq(List.of("git", "status", "--porcelain")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "status err"));
        assertThatThrownBy(() -> service.commitChanges(tempDir, "msg"))
            .isInstanceOf(WorkspaceException.class);

        when(mocked.execute(eq(List.of("git", "status", "--porcelain")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(" M File.java\n"));
        when(mocked.execute(eq(List.of("git", "add", "-A")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "add err"));
        assertThatThrownBy(() -> service.commitChanges(tempDir, "msg"))
            .isInstanceOf(WorkspaceException.class);

        when(mocked.execute(eq(List.of("git", "add", "-A")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(eq(List.of("git", "commit", "-m", "msg")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "commit err"));
        assertThatThrownBy(() -> service.commitChanges(tempDir, "msg"))
            .isInstanceOf(WorkspaceException.class);

        when(mocked.execute(eq(List.of("git", "reset", "--hard", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "reset err"));
        assertThatThrownBy(() -> service.resetToBase(tempDir, "HEAD"))
            .isInstanceOf(WorkspaceException.class);

        when(mocked.execute(eq(List.of("git", "reset", "--hard", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(any(), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""))
            .thenReturn(ProcessResultMother.failure(1, "", "clean err"));
        // Stub clean specifically
        when(mocked.execute(
            eq(List.of("git", "clean", "-fd", "-e", "state.json", "-e", "worker.log", "-e", "target-agent", "-e", ".cache-agent")),
            eq(tempDir),
            any(Duration.class)
        )).thenReturn(ProcessResultMother.failure(1, "", "clean err"));
        assertThatThrownBy(() -> service.resetToBase(tempDir, "HEAD"))
            .isInstanceOf(WorkspaceException.class);

        when(mocked.execute(eq(List.of("git", "worktree", "prune")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(eq(List.of("git", "branch", "-D", "feature/x")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "branch err"));
        assertThatThrownBy(() -> service.removeWorktree(tempDir, "TASK-99", true, "feature/x"))
            .isInstanceOf(WorkspaceException.class);
    }

    @Test
    @DisplayName("Given custom target-dir - when resetToBase with targetDir called - then excludes custom target-dir during git clean")
    void givenCustomTargetDir_whenResetToBase_thenExcludesCustomTargetDir() {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        when(mocked.execute(eq(List.of("git", "reset", "--hard", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(
            eq(List.of("git", "clean", "-fd", "-e", "state.json", "-e", "worker.log", "-e", "target-custom", "-e", ".cache-agent")),
            eq(tempDir),
            any(Duration.class)
        )).thenReturn(ProcessResultMother.success(""));

        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());
        service.resetToBase(tempDir, "HEAD", "target-custom");

        verify(mocked).execute(
            eq(List.of("git", "clean", "-fd", "-e", "state.json", "-e", "worker.log", "-e", "target-custom", "-e", ".cache-agent")),
            eq(tempDir),
            any(Duration.class)
        );
    }

    @Test
    @DisplayName("Given flag-like baseCommit or null commit message - when git operations called - then throws SecurityException or IllegalArgumentException")
    void givenUnsafeBaseCommitOrNullMessage_whenCalled_thenRejectsInputs() throws IOException {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());

        assertThatThrownBy(() -> service.resetToBase(tempDir, "-bad-ref"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.resetToBase(tempDir, "   "))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.commitChanges(tempDir, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.commitChanges(tempDir, "   "))
            .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> service.isGitRepository(null)).isInstanceOf(NullPointerException.class);
        assertThat(service.isGitRepository(tempDir.resolve("missing"))).isFalse();
        assertThat(service.listWorktreeTaskIds(tempDir.resolve("no-worktrees"))).isEmpty();
        service.removeWorktree(tempDir, "TASK-NO-BRANCH", true, "   ");
        service.removeWorktree(tempDir, "TASK-NULL-BRANCH", true, "");

        // Failing stash apply in hydration + non-stash isolation path
        when(mocked.execute(eq(List.of("git", "rev-parse", "HEAD")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("deadbeef"));
        when(mocked.execute(eq(List.of("git", "worktree", "prune")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(eq(List.of("git", "show-ref", "--verify", "--quiet", "refs/heads/feature/TASK-HYD-1-slug")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", ""));
        when(mocked.execute(argThat(cmd -> nonNull(cmd) && cmd.size() >= 3 && "add".equals(cmd.get(2))), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(eq(List.of("git", "status", "--porcelain")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(" M Dirty.java\n"));
        when(mocked.execute(eq(List.of("git", "stash", "create")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("stashsha123\n"));
        when(mocked.execute(eq(List.of("git", "stash", "apply", "stashsha123")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "conflict"));

        DevAgentConfig.IsolationConfig defaultIsolation = configLoader.loadFromYaml("").isolation();
        assertThatThrownBy(() -> service.allocateWorktree(tempDir, "TASK-HYD-1", "slug", defaultIsolation, "target-agent"))
            .isInstanceOf(WorkspaceException.class);

        // autoStashUncommitted=false skips stash/hydration; failing status/false stdout in isGitRepository; clean commitChanges -> false
        DevAgentConfig.IsolationConfig noStashIso = mock(DevAgentConfig.IsolationConfig.class);
        when(noStashIso.branchTemplate()).thenReturn("feature/{task-id}-{story-slug}");
        when(noStashIso.autoStashUncommitted()).thenReturn(false);
        when(mocked.execute(eq(List.of("git", "show-ref", "--verify", "--quiet", "refs/heads/feature/TASK-NOSTASH-slug")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", ""));
        WorktreeAllocation noStashAlloc = service.allocateWorktree(tempDir, "TASK-NOSTASH", "slug", noStashIso, "target-agent");
        assertThat(noStashAlloc.hydrated()).isFalse();

        when(mocked.execute(eq(List.of("git", "status", "--porcelain")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        assertThat(service.commitChanges(tempDir, "no changes")).isFalse();

        when(mocked.execute(eq(List.of("git", "rev-parse", "--is-inside-work-tree")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(128, "", "not git"))
            .thenReturn(ProcessResultMother.success("false"));
        assertThat(service.isGitRepository(tempDir)).isFalse();
        assertThat(service.isGitRepository(tempDir)).isFalse();

        Path wtDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-SUB"));
        Files.writeString(tempDir.resolve(".git/dev-agent-worktrees/not-a-dir.txt"), "x");
        assertThat(service.listWorktreeTaskIds(tempDir)).containsExactly("TASK-SUB");
        assertThat(wtDir).isDirectory();

        // removeWorktree when worktreeDir physically exists with nested file deletes residuals cleanly
        Files.writeString(wtDir.resolve("leftover.txt"), "residual");
        service.removeWorktree(tempDir, "TASK-SUB", false, "");
        assertThat(wtDir).doesNotExist();
    }

    @Test
    @DisplayName("Given failing branch attach, blank stash create, bad HEAD, or blocked dir - when allocateWorktree called - then handles or throws WorkspaceException")
    void givenFailingAllocationBranches_whenAllocated_thenHandlesCleanly() throws IOException {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());

        when(mocked.execute(eq(List.of("git", "rev-parse", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("deadbeef"));
        when(mocked.execute(eq(List.of("git", "worktree", "prune")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(eq(List.of("git", "show-ref", "--verify", "--quiet", "refs/heads/feature/TASK-FAIL-ADD-slug")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        DevAgentConfig.IsolationConfig defaultIso = configLoader.loadFromYaml("").isolation();
        when(mocked.execute(argThat(cmd -> nonNull(cmd) && cmd.size() >= 3 && "add".equals(cmd.get(2))), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "add error"));
        assertThatThrownBy(() -> service.allocateWorktree(tempDir, "TASK-FAIL-ADD", "slug", defaultIso, "target-agent"))
            .isInstanceOf(WorkspaceException.class);

        when(mocked.execute(argThat(cmd -> nonNull(cmd) && cmd.size() >= 3 && "add".equals(cmd.get(2))), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(eq(List.of("git", "status", "--porcelain")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(" M Dirty.java\n"));
        when(mocked.execute(eq(List.of("git", "stash", "create")), any(Path.class), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("   "));
        WorktreeAllocation blankStash = service.allocateWorktree(tempDir, "TASK-FAIL-ADD", "slug", defaultIso, "target-agent");
        assertThat(blankStash.hydrated()).isFalse();

        when(mocked.execute(eq(List.of("git", "rev-parse", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "no head"))
            .thenReturn(ProcessResultMother.success("  "));
        assertThatThrownBy(() -> service.allocateWorktree(tempDir, "TASK-NOHEAD", "slug", defaultIso, "target-agent"))
            .isInstanceOf(WorkspaceException.class);
        assertThatThrownBy(() -> service.allocateWorktree(tempDir, "TASK-BLANKHEAD", "slug", defaultIso, "target-agent"))
            .isInstanceOf(WorkspaceException.class);

        Path blockedRepo = Files.createDirectories(tempDir.resolve("blocked-wt-repo"));
        Files.createDirectories(blockedRepo.resolve(".git"));
        Files.writeString(blockedRepo.resolve(".git/dev-agent-worktrees"), "file blocking dir");
        when(mocked.execute(eq(List.of("git", "rev-parse", "HEAD")), eq(blockedRepo.toRealPath()), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("deadbeef"));
        assertThatThrownBy(() -> service.allocateWorktree(blockedRepo, "TASK-BLK", "slug", defaultIso, "target-agent"))
            .isInstanceOf(WorkspaceException.class);
    }

    @Test
    @DisplayName("Given remote git operations - when hasRemote, pushBranch, and resolveCurrentCommit called - then enforce safety and redact errors")
    void givenRemoteGitOperations_whenCalled_thenEnforceSafetyAndRedactErrors() {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());

        when(mocked.execute(eq(List.of("git", "remote", "get-url", "origin")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("https://github.com/thoweber/dev-agent.git\n"))
            .thenReturn(ProcessResultMother.failure(2, "", "No such remote"));
        assertThat(service.hasRemote(tempDir, "origin")).isTrue();
        assertThat(service.hasRemote(tempDir, "origin")).isFalse();
        assertThatThrownBy(() -> service.hasRemote(null, "origin")).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> service.hasRemote(tempDir, "-evil"))
            .isInstanceOf(SecurityException.class);

        when(mocked.execute(eq(List.of("git", "push", "-u", "origin", "feature/TASK-1-ci")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""))
            .thenReturn(ProcessResultMother.failure(1, "", "fatal: https://user:ghp_1234567890abcdefghijklmnopqrstuvwxyz1234@github.com rejected"));
        service.pushBranch(tempDir, "feature/TASK-1-ci");
        assertThatThrownBy(() -> service.pushBranch(tempDir, "feature/TASK-1-ci"))
            .isInstanceOf(WorkspaceException.class)
            .hasMessageNotContaining("ghp_1234567890");

        when(mocked.execute(eq(List.of("git", "rev-parse", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("abc987\n"));
        assertThat(service.resolveCurrentCommit(tempDir)).isEqualTo("abc987");
    }

    @Test
    @DisplayName("Given tracked and untracked files in git repo - when computeDiffAgainstBase called - then includes both without mutating index")
    void givenTrackedAndUntrackedFiles_whenComputeDiffAgainstBase_thenIncludesBoth() throws Exception {
        SubprocessExecutor real = new SubprocessExecutor();
        Path repo = Files.createDirectories(tempDir.resolve("diff-repo"));
        initGitRepo(real, repo);
        Files.createDirectories(repo.resolve("src"));
        Files.writeString(repo.resolve("src/Existing.java"), "class Existing { int a = 1; }\n");
        runGit(real, repo, "add", ".");
        runGit(real, repo, "commit", "-m", "initial");
        String baseSha = new GitWorktreeService(real, new GitExcludeManager()).resolveCurrentCommit(repo);

        Files.writeString(repo.resolve("src/Existing.java"), "class Existing { int a = 2; }\n");
        Files.writeString(repo.resolve("src/BrandNew.java"), "class BrandNew {}\n");
        Files.writeString(repo.resolve("state.json"), "{\"ignored\":true}\n");
        Files.writeString(repo.resolve("worker.log"), "ignored log\n");
        Files.createDirectories(repo.resolve(".cache-agent"));
        Files.writeString(repo.resolve(".cache-agent/cache.bin"), "ignored cache");
        Files.createDirectories(repo.resolve("target-agent"));
        Files.writeString(repo.resolve("target-agent/out.class"), "ignored target");
        Files.createSymbolicLink(repo.resolve("src/SymNew.java"), repo.resolve("src/Existing.java"));

        GitWorktreeService service = new GitWorktreeService(real, new GitExcludeManager());
        String diff = service.computeDiffAgainstBase(repo, baseSha);

        assertThat(diff)
            .contains("Existing.java", "BrandNew.java")
            .doesNotContain("state.json", "worker.log", "cache.bin", "out.class", "SymNew.java");
        assertThatThrownBy(() -> service.computeDiffAgainstBase(repo, "--bad"))
            .isInstanceOf(SecurityException.class);

        // Verify unsafe untracked path entries returned by mocked git ls-files are filtered cleanly
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        GitWorktreeService mockedDiffService = new GitWorktreeService(mocked, new GitExcludeManager());
        when(mocked.execute(eq(List.of("git", "diff", "base-sha")), eq(repo), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "diff err"))
            .thenReturn(ProcessResultMother.success("diff line without newline"));
        when(mocked.execute(eq(List.of("git", "ls-files", "--others", "--exclude-standard")), eq(repo), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "ls err"))
            .thenReturn(ProcessResultMother.success("-bad\n../escape\n.cache-agent\ntarget-agent\nsafe.txt\n"));
        when(mocked.execute(eq(List.of("git", "diff", "--no-index", "--", "/dev/null", "safe.txt")), eq(repo), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("+safe"));

        assertThat(mockedDiffService.computeDiffAgainstBase(repo, "base-sha")).isEmpty();
        assertThat(mockedDiffService.computeDiffAgainstBase(repo, "base-sha"))
            .contains("diff line without newline", "+safe")
            .doesNotContain("-bad", "../escape");
    }

    @Test
    @DisplayName("Given hasRemote and computeDiffAgainstBase edge inputs - when invoked - then handles nulls, flags, and blank git outputs cleanly")
    void givenRemoteAndDiffEdgeCases_whenInvoked_thenHandlesSafely(@TempDir Path edgeRepo) {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());

        assertThatThrownBy(() -> service.hasRemote(edgeRepo, "")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.hasRemote(edgeRepo, "  ")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.hasRemote(edgeRepo, "-origin")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.hasRemote(null, "origin")).isInstanceOf(NullPointerException.class);
        Path missingDir = edgeRepo.resolve("missing");
        assertThat(service.hasRemote(missingDir, "origin")).isFalse();

        when(mocked.execute(eq(List.of("git", "remote", "get-url", "origin")), eq(edgeRepo), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "err"))
            .thenReturn(ProcessResultMother.success("   "))
            .thenReturn(ProcessResultMother.success("https://github.com/thoweber/dev-agent.git"));

        assertThat(service.hasRemote(edgeRepo, "origin")).isFalse();
        assertThat(service.hasRemote(edgeRepo, "origin")).isFalse();
        assertThat(service.hasRemote(edgeRepo, "origin")).isTrue();

        assertThatThrownBy(() -> service.computeDiffAgainstBase(edgeRepo, "")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.computeDiffAgainstBase(edgeRepo, "   ")).isInstanceOf(SecurityException.class);

        when(mocked.execute(eq(List.of("git", "diff", "main")), eq(edgeRepo), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("  "))
            .thenReturn(ProcessResultMother.success("tracked diff\n"));
        when(mocked.execute(eq(List.of("git", "ls-files", "--others", "--exclude-standard")), eq(edgeRepo), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", ""))
            .thenReturn(ProcessResultMother.success("   "));
        assertThat(service.computeDiffAgainstBase(edgeRepo, "main")).isEmpty();
        assertThat(service.computeDiffAgainstBase(edgeRepo, "main")).isEqualTo("tracked diff\n");

        when(mocked.execute(eq(List.of("git", "diff", "head-1")), eq(edgeRepo), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(mocked.execute(eq(List.of("git", "ls-files", "--others", "--exclude-standard")), eq(edgeRepo), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("empty.txt"));
        when(mocked.execute(eq(List.of("git", "diff", "--no-index", "--", "/dev/null", "empty.txt")), eq(edgeRepo), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        assertThat(service.computeDiffAgainstBase(edgeRepo, "head-1")).isEmpty();
    }

    @Test
    @DisplayName("Given real Git repo with tracked and untracked files - when createCandidateSnapshot called - then captures both without mutating working tree or index")
    void givenTrackedAndUntrackedFiles_whenCreateCandidateSnapshot_thenCapturesBothWithoutMutatingStatus(@TempDir Path snapRepo) throws Exception {
        SubprocessExecutor realExecutor = new SubprocessExecutor();
        initGitRepo(realExecutor, snapRepo);
        Files.writeString(snapRepo.resolve("Tracked.java"), "class Tracked { int v = 1; }\n");
        Files.writeString(snapRepo.resolve(".gitignore"), "ignored.log\n");
        runGit(realExecutor, snapRepo, "add", "Tracked.java", ".gitignore");
        runGit(realExecutor, snapRepo, "commit", "-m", "initial");
        String baseHead = realExecutor.execute(List.of("git", "rev-parse", "HEAD"), snapRepo, Duration.ofSeconds(5)).stdOut().trim();

        // Create both a tracked modification, a new untracked file, and a gitignored file
        Files.writeString(snapRepo.resolve("Tracked.java"), "class Tracked { int v = 2; }\n");
        Files.writeString(snapRepo.resolve("NewFeature.java"), "class NewFeature {}\n");
        Files.writeString(snapRepo.resolve("ignored.log"), "secret ignored\n");

        GitWorktreeService service = new GitWorktreeService(realExecutor, new GitExcludeManager());
        String snapshotSha = service.createCandidateSnapshot(snapRepo);

        assertThat(snapshotSha).isNotBlank().isNotEqualTo(baseHead);
        // Working tree and index must remain untouched (NewFeature.java still untracked, Tracked.java still unstaged modified)
        String porcelain = realExecutor.execute(List.of("git", "status", "--porcelain"), snapRepo, Duration.ofSeconds(5)).stdOut();
        assertThat(porcelain)
            .contains(" M Tracked.java")
            .contains("?? NewFeature.java");
        assertThat(service.listChangedFilesBetween(snapRepo, baseHead, snapshotSha))
            .containsExactlyInAnyOrder("Tracked.java", "NewFeature.java")
            .doesNotContain("ignored.log");
        assertThat(service.computeDiffBetween(snapRepo, baseHead, snapshotSha))
            .contains("int v = 2")
            .contains("class NewFeature {}");

        // Clean working tree returns HEAD
        runGit(realExecutor, snapRepo, "add", "-A");
        runGit(realExecutor, snapRepo, "commit", "-m", "commit all");
        String cleanHead = service.resolveCurrentCommit(snapRepo);
        assertThat(service.createCandidateSnapshot(snapRepo)).isEqualTo(cleanHead);
    }

    @Test
    @DisplayName("Given computeDiffBetween and listChangedFilesBetween - when invoked - then handle refs and subprocess results")
    void givenComputeDiffBetweenAndListChangedFiles_whenInvoked_thenHandlesAllPaths(@TempDir Path snapRepo) {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());

        when(mocked.execute(eq(List.of("git", "diff", "a..b")), eq(snapRepo), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("+line"))
            .thenReturn(ProcessResultMother.failure(1, "", "err"));
        assertThat(service.computeDiffBetween(snapRepo, "a", "b")).isEqualTo("+line");
        assertThat(service.computeDiffBetween(snapRepo, "a", "b")).isEmpty();

        when(mocked.execute(eq(List.of("git", "diff", "--name-only", "a..b")), eq(snapRepo), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("A.java\n\nB.java\n"))
            .thenReturn(ProcessResultMother.failure(1, "", "err"));
        assertThat(service.listChangedFilesBetween(snapRepo, "a", "b")).containsExactly("A.java", "B.java");
        assertThat(service.listChangedFilesBetween(snapRepo, "a", "b")).isEmpty();

        assertThatThrownBy(() -> service.computeDiffBetween(snapRepo, "", "b")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.computeDiffBetween(snapRepo, "a", "-b")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.listChangedFilesBetween(snapRepo, " ", "b")).isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given failing git subprocess steps during createCandidateSnapshot - when invoked - then falls back cleanly to HEAD")
    void givenSnapshotStepFailures_whenCreateCandidateSnapshot_thenFallsBackToHead(@TempDir Path snapDir) {
        SubprocessExecutor mocked = mock(SubprocessExecutor.class);
        GitWorktreeService service = new GitWorktreeService(mocked, new GitExcludeManager());

        when(mocked.execute(eq(List.of("git", "rev-parse", "HEAD")), eq(snapDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("head-sha"));

        // 1) git rev-parse --git-dir fails -> falls back to HEAD
        when(mocked.execute(eq(List.of("git", "status", "--porcelain")), eq(snapDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("?? New.java\n"));
        when(mocked.execute(eq(List.of("git", "rev-parse", "--git-dir")), eq(snapDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "no git dir"));
        assertThat(service.createCandidateSnapshot(snapDir)).isEqualTo("head-sha");

        // 2) read-tree fails, add fails, write-tree fails, commit-tree fails -> all fall back to HEAD
        when(mocked.execute(eq(List.of("git", "rev-parse", "--git-dir")), eq(snapDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(".git\n"));
        when(mocked.execute(eq(List.of("git", "read-tree", "head-sha")), eq(snapDir), any(Duration.class), any(Map.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "read-tree err"))
            .thenReturn(ProcessResultMother.success(""));
        assertThat(service.createCandidateSnapshot(snapDir)).isEqualTo("head-sha");

        when(mocked.execute(eq(List.of("git", "add", "-A")), eq(snapDir), any(Duration.class), any(Map.class)))
            .thenReturn(ProcessResultMother.failure(1, "", "add err"))
            .thenReturn(ProcessResultMother.success(""));
        assertThat(service.createCandidateSnapshot(snapDir)).isEqualTo("head-sha");

        when(mocked.execute(eq(List.of("git", "write-tree")), eq(snapDir), any(Duration.class), any(Map.class)))
            .thenReturn(ProcessResultMother.success("   "))
            .thenReturn(ProcessResultMother.success("tree-sha\n"));
        assertThat(service.createCandidateSnapshot(snapDir)).isEqualTo("head-sha");

        when(mocked.execute(
            eq(List.of("git", "commit-tree", "tree-sha", "-p", "head-sha", "-m", "dev-agent candidate snapshot")),
            eq(snapDir),
            any(Duration.class),
            any(Map.class)
        )).thenReturn(ProcessResultMother.failure(1, "", "commit-tree err"));
        assertThat(service.createCandidateSnapshot(snapDir)).isEqualTo("head-sha");

        // 3) commitChanges rejects null/blank messages and returns false on clean status
        assertThatThrownBy(() -> service.commitChanges(snapDir, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.commitChanges(snapDir, "   ")).isInstanceOf(IllegalArgumentException.class);
        when(mocked.execute(eq(List.of("git", "status", "--porcelain")), eq(snapDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("   "));
        assertThat(service.commitChanges(snapDir, "chore: noop")).isFalse();
        assertThatThrownBy(() -> service.isGitRepository(null)).isInstanceOf(NullPointerException.class);

        // 4) resolveSnapshotIndexPath handles blank git-dir, absolute git-dir, and RuntimeException
        when(mocked.execute(eq(List.of("git", "status", "--porcelain")), eq(snapDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(" M App.java\n"));
        when(mocked.execute(eq(List.of("git", "rev-parse", "--git-dir")), eq(snapDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("   "))
            .thenReturn(ProcessResultMother.success(snapDir.resolve(".git").toAbsolutePath().toString() + "\n"));
        assertThat(service.createCandidateSnapshot(snapDir)).isEqualTo("head-sha");
        when(mocked.execute(eq(List.of("git", "read-tree", "head-sha")), eq(snapDir), any(Duration.class), any(Map.class)))
            .thenThrow(new IllegalStateException("index error"));
        assertThat(service.createCandidateSnapshot(snapDir)).isEqualTo("head-sha");
    }

    private static void initGitRepo(SubprocessExecutor executor, Path dir) {
        runGit(executor, dir, "init");
        runGit(executor, dir, "config", "user.email", "test@dev-agent.local");
        runGit(executor, dir, "config", "user.name", "Dev Agent Test");
    }

    private static void runGit(SubprocessExecutor executor, Path dir, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        ProcessResult result = executor.execute(cmd, dir, Duration.ofSeconds(10));
        assertThat(result.isSuccess()).as("git %s failed: %s", String.join(" ", args), result.stdErr()).isTrue();
    }
}
