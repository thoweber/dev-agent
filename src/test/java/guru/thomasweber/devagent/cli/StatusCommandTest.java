package guru.thomasweber.devagent.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.ChatMessage;
import guru.thomasweber.devagent.model.ModelCost;
import guru.thomasweber.devagent.model.StatusPayload;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import guru.thomasweber.devagent.workspace.MarkdownParserService;
import guru.thomasweber.devagent.workspace.StateSocketService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StatusCommandTest {

    @TempDir
    Path tempDir;

    private static StatusCommand newStatusCommand() {
        return newStatusCommand(JacksonTestFixture.stateSocketService());
    }

    private static StatusCommand newStatusCommand(StateSocketService socketService) {
        return new StatusCommand(socketService, new MarkdownParserService(), JacksonTestFixture.objectMapper());
    }

    @Test
    @DisplayName("Given status command - when executed with default options - then outputs non-locking socket checking message and exit code 0")
    void testDefaultExecution() {
        StatusCommand command = newStatusCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--dir=" + tempDir);

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains(
            "[dev-agent] Checking active task sockets...",
            "[dev-agent] No active background tasks detected."
        );
        assertThat(command.isJson()).isFalse();
        assertThat(command.isAll()).isFalse();
    }

    @Test
    @DisplayName("Given status command - when executed with --json - then outputs JSON formatted payload with empty active tasks")
    void testJsonExecution() {
        StatusCommand command = newStatusCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--dir=" + tempDir, "--json");

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains("{\"activeTasks\":[],\"message\":\"No active background tasks detected.\"}");
        assertThat(command.isJson()).isTrue();
    }

    @Test
    @DisplayName("Given status command - when executed with --all - then flags isAll as true")
    void testAllFlagParsing() {
        StatusCommand command = newStatusCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--dir=" + tempDir, "--all");

        assertThat(exitCode).isZero();
        assertThat(command.isAll()).isTrue();
        assertThat(sw.toString()).contains("[dev-agent] No active background tasks detected.");
    }

    @Test
    @DisplayName("Given status command - when executed with --help - then outputs status subcommand usage and exit code 0")
    void testHelpOption() {
        StatusCommand command = newStatusCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--help");

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains(
            "Usage: status",
            "--all",
            "--json",
            "-d, --dir, --workspace"
        );
    }

    @Test
    @DisplayName("Given status command - when executed with --dir - then resolves workspace root directory")
    void testDirectoryOption() {
        StatusCommand command = newStatusCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--dir=" + tempDir.toString(), "--all", "--json");

        assertThat(exitCode).isZero();
        assertThat(command.isAll()).isTrue();
        assertThat(command.isJson()).isTrue();
        assertThat(command.getDir()).isEqualTo(tempDir.toString());
    }

    @Test
    @DisplayName("Given active and stale state.json sockets - when status executed - then displays live telemetry and JSON payload without JDBC")
    void testStatusReadsStateSocketsAndJson() {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        WorktreeState active = WorktreeStateMother.active("TASK-LIVE", ProcessHandle.current().pid());
        WorktreeState stale = WorktreeStateMother.crashed("TASK-STALE");
        socketService.writeHeartbeat(tempDir, active);
        socketService.writeHeartbeat(tempDir, stale);

        StatusCommand command = newStatusCommand(socketService);
        CommandLine cmd = new CommandLine(command);
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("--dir=" + tempDir);
        assertThat(exitCode).isZero();
        assertThat(out.toString())
            .contains("TASK-LIVE", "RUNNING", "TASK-STALE", "STALE");

        StringWriter jsonOut = new StringWriter();
        cmd.setOut(new PrintWriter(jsonOut));
        int jsonExit = cmd.execute("--dir=" + tempDir, "--json");
        assertThat(jsonExit).isZero();
        assertThat(jsonOut.toString())
            .contains("\"activeTasks\"", "\"TASK-LIVE\"", "\"TASK-STALE\"");
    }

    @Test
    @DisplayName("Given historical .agents/runs markdown journals - when status --all executed - then includes historical runs")
    void testStatusAllIncludesMarkdownJournals() throws IOException {
        Files.createDirectories(tempDir.resolve(".agents/runs"));
        Files.writeString(tempDir.resolve(".agents/runs/TASK-HIST.md"), """
            ---
            task_id: "TASK-HIST"
            project_id: "proj-1"
            status: "COMPLETED"
            current_phase: "COMPLETED"
            branch: "feature/TASK-HIST-old"
            pid: 0
            updated_at: "2026-11-16T18:00:00Z"
            ---
            # Task Execution Journal: TASK-HIST
            """);

        StatusCommand command = newStatusCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("--dir=" + tempDir, "--all");
        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("TASK-HIST", "COMPLETED");

        Path outsideSecret = Files.writeString(tempDir.resolve("outside.md"), """
            ---
            task_id: "TASK-LEAK"
            status: "COMPLETED"
            ---
            """);
        Files.createSymbolicLink(tempDir.resolve(".agents/runs/TASK-LEAK.md"), outsideSecret);

        StringWriter outAfterSymlink = new StringWriter();
        cmd.setOut(new PrintWriter(outAfterSymlink));
        assertThat(cmd.execute("--dir=" + tempDir, "--all")).isZero();
        assertThat(outAfterSymlink.toString()).doesNotContain("TASK-LEAK");
    }

    @Test
    @DisplayName("Given queued state socket and malformed journals - when status --all executed - then formats QUEUED and handles edge metadata")
    void testStatusAllEdgeCasesAndJsonFailure() throws IOException {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        socketService.writeHeartbeat(tempDir, WorktreeStateMother.queued("TASK-Q1").toBuilder()
            .modelCost(ModelCost.ZERO)
            .branch(BranchName.of("feature/TASK-Q1"))
            .build());
        Files.createDirectories(tempDir.resolve(".agents/runs"));
        Files.writeString(tempDir.resolve(".agents/runs/ignore-no-id.md"), """
            ---
            status: "COMPLETED"
            ---
            No task id
            """);
        Files.writeString(tempDir.resolve(".agents/runs/unknown-fields.md"), """
            ---
            task_id: "TASK-UNK"
            status: "NOT_A_REAL_STATUS"
            branch: "feature/ghp_1234567890abcdef1234567890abcdef1234"
            updated_at: "unknown"
            ---
            Unknown values
            """);

        StatusCommand command = newStatusCommand(socketService);
        CommandLine cmd = new CommandLine(command);
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("--dir=" + tempDir, "--all");

        assertThat(exitCode).isZero();
        assertThat(out.toString())
            .contains("TASK-Q1", "QUEUED", "$0", "feature/TASK-Q1", "TASK-UNK", "COMPLETED", "REDACTED_CREDENTIAL")
            .doesNotContain("ghp_1234567890abcdef1234567890abcdef1234");

        ObjectMapper failingMapper = mock(ObjectMapper.class);
        when(failingMapper.writeValueAsString(any(StatusPayload.class)))
            .thenThrow(new JsonProcessingException("mock \"quoted\"\nserialization boom") {});
        StatusCommand failingCommand = new StatusCommand(socketService, new MarkdownParserService(), failingMapper);
        CommandLine failingCmd = new CommandLine(failingCommand);
        StringWriter errJsonOut = new StringWriter();
        failingCmd.setOut(new PrintWriter(errJsonOut));

        int jsonExit = failingCmd.execute("--dir=" + tempDir, "--json");
        assertThat(jsonExit).isZero();
        StatusPayload fallback = JacksonTestFixture.objectMapper().readValue(errJsonOut.toString(), StatusPayload.class);
        assertThat(fallback.message()).contains("Serialization error: mock \"quoted\"");
    }

    @Test
    @DisplayName("Given symlinked .agents directory or non-md files - when status --all executed - then skips safely")
    void testStatusSkipsSymlinkedAgentsDirAndNonMarkdownFiles() throws IOException {
        Path externalDir = Files.createDirectories(tempDir.resolve("ext-agents"));
        Path repoSym = Files.createDirectories(tempDir.resolve("repo-sym-agents"));
        Files.createSymbolicLink(repoSym.resolve(".agents"), externalDir);

        StatusCommand command = newStatusCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));
        assertThat(cmd.execute("--dir=" + repoSym, "--all")).isZero();
        assertThat(out.toString()).contains("No active background tasks detected.");

        Path runsDir = Files.createDirectories(tempDir.resolve(".agents/runs"));
        Files.createDirectories(runsDir.resolve("subdir.md"));
        Files.writeString(runsDir.resolve("notes.txt"), "not markdown");
        Files.writeString(runsDir.resolve("valid-date.md"), """
            ---
            task_id: "TASK-DATE-1"
            status: ""
            updated_at: "2026-11-16T10:00:00Z"
            ---
            Valid timestamp
            """);
        Files.writeString(runsDir.resolve("bad-date.md"), """
            ---
            task_id: "TASK-BAD-DATE"
            updated_at: "not-an-instant"
            ---
            Invalid timestamp
            """);
        Files.writeString(runsDir.resolve("blank-id.md"), """
            ---
            task_id: "  "
            ---
            Blank id
            """);
        assertThat(cmd.execute("--dir=" + tempDir, "--all")).isZero();
        assertThat(out.toString()).contains("TASK-DATE-1", "TASK-BAD-DATE");

        // Empty workspace --json branch
        Path emptyRepo = Files.createDirectories(tempDir.resolve("empty-json-repo"));
        StringWriter emptyJsonOut = new StringWriter();
        CommandLine emptyCmd = new CommandLine(newStatusCommand());
        emptyCmd.setOut(new PrintWriter(emptyJsonOut));
        assertThat(emptyCmd.execute("--dir=" + emptyRepo, "--json")).isZero();
        assertThat(emptyJsonOut.toString()).contains("No active background tasks detected.");

        // Unreadable .agents/runs directory falls back gracefully on status --all
        Files.setPosixFilePermissions(runsDir, PosixFilePermissions.fromString("---------"));
        AutoCloseable restoreRunsPerms = () -> Files.setPosixFilePermissions(runsDir, PosixFilePermissions.fromString("rwxr-xr-x"));
        try (restoreRunsPerms) {
            assertThat(cmd.execute("--dir=" + tempDir, "--all")).isZero();
        } catch (Exception e) {
            throw new IOException(e);
        }
    }

    @Test
    @DisplayName("Given active socket with remote stage message - when status runs - then displays progress message in phase")
    void givenActiveSocketWithRemoteStageMessage_whenRun_thenDisplaysProgressMessageInPhase() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-STAGE-1"));
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        socketService.writeHeartbeat(
            tempDir,
            WorktreeStateMother.builder("TASK-STAGE-1")
                .status(TaskStatus.CI_POLLING)
                .lastMessage(ChatMessage.of("SONAR_REMEDIATION: polling quality gate"))
                .worktreePath(worktreeDir)
                .build()
        );

        StatusCommand command = newStatusCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--dir=" + tempDir);

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains("phase=SONAR_REMEDIATION: polling quality gate");
    }
}
