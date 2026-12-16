package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DetachedWorkerLauncherTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given valid repoRoot and taskId - when buildWorkerCommand called - then constructs hidden worker CLI invocation")
    void givenRepoRootAndTaskId_whenBuildWorkerCommand_thenBuildsWorkerInvocation() {
        DetachedWorkerLauncher launcher = JacksonTestFixture.detachedWorkerLauncher();
        List<String> command = launcher.buildWorkerCommand(tempDir, "TASK-701", "Add metrics");

        assertThat(command)
            .isNotEmpty()
            .contains("--dir", tempDir.toString(), "worker", "--task-id", "TASK-701", "--instruction=Add metrics");
    }

    @Test
    @DisplayName("Given valid command and worker.log target - when launchCommand executed - then spawns detached process and captures log output")
    void givenCommandAndLogFile_whenLaunchCommand_thenSpawnsProcessAndWritesLog() {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        DetachedWorkerLauncher launcher = new DetachedWorkerLauncher(socketService);
        Path logFile = socketService.resolveWorkerLogFile(tempDir, "TASK-702");

        List<String> shortLived = List.of("sh", "-c", "echo detached-worker-hello");
        long pid = launcher.launchCommand(shortLived, tempDir, logFile);

        assertThat(pid).isPositive();
        Awaitility.await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
            assertThat(Files.readString(logFile)).contains("detached-worker-hello")
        );
    }

    @Test
    @DisplayName("Given invalid executable or empty command - when launchCommand or launchWorker called - then throws WorkspaceException or SecurityException")
    void givenInvalidArguments_whenCalled_thenThrowsExpectedException() {
        DetachedWorkerLauncher launcher = JacksonTestFixture.detachedWorkerLauncher();

        assertThatThrownBy(() -> launcher.launchWorker(tempDir, "../bad", "story"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> launcher.buildWorkerCommand(tempDir, "../bad", "story"))
            .isInstanceOf(SecurityException.class);

        Path logFile = tempDir.resolve("worker.log");
        List<String> missingCommand = List.of("/nonexistent/binary/xyz-999");
        assertThatThrownBy(() -> launcher.launchCommand(missingCommand, tempDir, logFile))
            .isInstanceOf(WorkspaceException.class);
        assertThatThrownBy(() -> launcher.launchCommand(List.of(), tempDir, logFile))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Given jar classpath and command launch - when buildWorkerCommand and launchCommand called - then resolves cleanly")
    void givenJarClasspathAndValidPaths_whenInvoked_thenResolvesCleanly() throws IOException {
        DetachedWorkerLauncher launcher = JacksonTestFixture.detachedWorkerLauncher();
        String originalClasspath = System.getProperty("java.class.path");
        String originalSunCmd = System.getProperty("sun.java.command");
        try {
            System.setProperty("java.class.path", "/opt/dev-agent/quarkus-run.jar");
            List<String> jarCmd = launcher.buildWorkerCommand(tempDir, "TASK-703", "");
            assertThat(jarCmd).contains("-jar", "/opt/dev-agent/quarkus-run.jar", "worker", "--task-id", "TASK-703", "--instruction=");

            String multiJarClasspath = "/opt/a.jar" + File.pathSeparator + "/opt/b.jar";
            System.setProperty("java.class.path", multiJarClasspath);
            System.setProperty("sun.java.command", "");
            List<String> fallbackMainCmd = launcher.buildWorkerCommand(tempDir, "TASK-704", "inst");
            assertThat(fallbackMainCmd).contains("-cp", multiJarClasspath, "io.quarkus.runner.GeneratedMain");

            System.setProperty("sun.java.command", "quarkus-run.jar --verbose");
            List<String> jarMainFallback = launcher.buildWorkerCommand(tempDir, "TASK-705", "inst");
            assertThat(jarMainFallback).contains("-cp", multiJarClasspath, "io.quarkus.runner.GeneratedMain");

            System.setProperty("sun.java.command", "guru.thomasweber.devagent.Main arg1");
            List<String> mainClassCmd = launcher.buildWorkerCommand(tempDir, "TASK-706", "inst");
            assertThat(mainClassCmd).contains("-cp", multiJarClasspath, "guru.thomasweber.devagent.Main");

            System.setProperty("sun.java.command", "quarkus");
            List<String> noDotMainCmd = launcher.buildWorkerCommand(tempDir, "TASK-707", "inst");
            assertThat(noDotMainCmd).contains("-cp", multiJarClasspath, "io.quarkus.runner.GeneratedMain");
        } finally {
            if (originalClasspath != null) {
                System.setProperty("java.class.path", originalClasspath);
            }
            if (originalSunCmd != null) {
                System.setProperty("sun.java.command", originalSunCmd);
            }
        }

        Path nestedLog = tempDir.resolve("logs/worker.log");
        long pid = launcher.launchCommand(List.of("sh", "-c", "true"), tempDir, nestedLog);
        assertThat(pid).isPositive();

        Path relLog = Path.of("detached-test-worker.log");
        try {
            long relPid = launcher.launchCommand(List.of("sh", "-c", "true"), tempDir, relLog);
            assertThat(relPid).isPositive();
        } finally {
            Files.deleteIfExists(relLog);
        }
    }

    @Test
    @DisplayName("Given dash-prefixed instruction - when buildWorkerCommand called - then encodes as --instruction=value")
    void givenDashPrefixedInstruction_whenBuildWorkerCommand_thenUsesEqualsOptionForm() {
        DetachedWorkerLauncher launcher = JacksonTestFixture.detachedWorkerLauncher();
        List<String> command = launcher.buildWorkerCommand(tempDir, "TASK-DASH", "- fix login bug");
        assertThat(command).contains("--instruction=- fix login bug");
    }

    @Test
    @DisplayName("Given existing worktree directory - when launchWorker invoked - then sets working directory to worktreeDir")
    void givenExistingWorktreeDir_whenLaunchWorker_thenUsesWorktreeAsWorkingDir() throws Exception {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-CWD"));
        DetachedWorkerLauncher spyLauncher = new DetachedWorkerLauncher(JacksonTestFixture.stateSocketService()) {
            @Override
            public List<String> buildWorkerCommand(
                Path repoRoot,
                String taskId,
                String instruction,
                int verbosityCount,
                boolean offline
            ) {
                return List.of("sh", "-c", "pwd");
            }
        };

        long pid = spyLauncher.launchWorker(tempDir, "TASK-CWD", "cwd test");
        assertThat(pid).isPositive();
        Path logFile = JacksonTestFixture.stateSocketService().resolveWorkerLogFile(tempDir, "TASK-CWD");
        Path expectedWorktree = worktreeDir.toRealPath();
        Awaitility.await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
            assertThat(Files.readString(logFile).trim()).isEqualTo(expectedWorktree.toString())
        );
    }

    @Test
    @DisplayName("Given verbosity counts 0 through 5 - when buildWorkerCommand called - then propagates clamped -v flags before worker")
    void givenVerbosityCount_whenBuildWorkerCommand_thenPropagatesClampedFlags() {
        DetachedWorkerLauncher launcher = JacksonTestFixture.detachedWorkerLauncher();

        List<String> silentCmd = launcher.buildWorkerCommand(tempDir, "TASK-V0", "story", 0);
        assertThat(silentCmd).noneMatch(arg -> arg.startsWith("-v"));

        List<String> warnCmd = launcher.buildWorkerCommand(tempDir, "TASK-V1", "story", 1);
        assertThat(warnCmd).containsSequence("-v", "worker");

        List<String> offlineCmd = launcher.buildWorkerCommand(tempDir, "TASK-OFF", "story", 2, true);
        assertThat(offlineCmd).contains("-vv", "worker", "--offline");

        List<String> debugCmd = launcher.buildWorkerCommand(tempDir, "TASK-V3", "story", 3);
        assertThat(debugCmd).containsSequence("-vvv", "worker");

        List<String> allCmd = launcher.buildWorkerCommand(tempDir, "TASK-V9", "story", 9);
        assertThat(allCmd).containsSequence("-vvvv", "worker");

        DetachedWorkerLauncher verboseSpy = new DetachedWorkerLauncher(JacksonTestFixture.stateSocketService()) {
            @Override
            public List<String> buildWorkerCommand(
                Path repoRoot,
                String taskId,
                String instruction,
                int verbosityCount,
                boolean offline
            ) {
                return List.of("sh", "-c", "echo v=" + verbosityCount);
            }
        };
        long pid = verboseSpy.launchWorker(tempDir, "TASK-V-RUN", "story", 3);
        assertThat(pid).isPositive();
        Path logFile = JacksonTestFixture.stateSocketService().resolveWorkerLogFile(tempDir, "TASK-V-RUN");
        Awaitility.await().atMost(Duration.ofSeconds(3)).untilAsserted(() ->
            assertThat(Files.readString(logFile).trim()).isEqualTo("v=3")
        );
    }
}
