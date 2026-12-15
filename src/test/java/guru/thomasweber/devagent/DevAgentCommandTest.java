package guru.thomasweber.devagent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import guru.thomasweber.devagent.cli.AbortCommand;
import guru.thomasweber.devagent.cli.FeatureCommand;
import guru.thomasweber.devagent.cli.LogsCommand;
import guru.thomasweber.devagent.cli.MetricsCommand;
import guru.thomasweber.devagent.cli.PlanCommand;
import guru.thomasweber.devagent.cli.ResumeCommand;
import guru.thomasweber.devagent.cli.StatusCommand;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static guru.thomasweber.devagent.testutil.CliOutputAssert.assertThatCli;

class DevAgentCommandTest {

    @TempDir
    Path tempDir;

    private static CommandLine commandLine(DevAgentCommand root) {
        return new CommandLine(root, JacksonTestFixture.cliCommandFactory());
    }

    @Test
    @DisplayName("Given root command - when invoked with --help - then prints usage and all subcommands")
    void testHelpOptionDisplaysSubcommands() {
        DevAgentCommand command = new DevAgentCommand();
        CommandLine cmd = commandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--help");

        assertThatCli(exitCode, sw.toString())
            .isSuccess()
            .containsAnsiFree(
                "dev-agent",
                "init",
                "plan",
                "feature",
                "status",
                "logs",
                "resume",
                "abort",
                "metrics"
            );
        assertThat(sw.toString()).doesNotContain("  worker ");
    }

    @Test
    @DisplayName("Given root command - when invoked with --version - then prints correct version")
    void testVersionOption() {
        DevAgentCommand command = new DevAgentCommand();
        CommandLine cmd = commandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--version");

        assertThatCli(exitCode, sw.toString())
            .isSuccess()
            .containsAnsiFree("1.0.0-SNAPSHOT");
    }

    @Test
    @DisplayName("Given root command - when executed directly - then prints summary and returns exit code 0")
    void testRootCommandExecution() {
        DevAgentCommand command = new DevAgentCommand();
        CommandLine cmd = commandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("-v", "--dir=" + tempDir.toString());

        assertThatCli(exitCode, sw.toString()).isSuccess();
        assertThat(command.isVerbose()).isTrue();
        assertThat(command.getDir()).isEqualTo(tempDir.toString());
    }

    @Test
    @DisplayName("Given root command - when executed with unrecognized subcommand - then returns error exit code")
    void testInvalidSubcommandReturnsErrorCode() {
        DevAgentCommand command = new DevAgentCommand();
        CommandLine cmd = commandLine(command);
        StringWriter err = new StringWriter();
        cmd.setErr(new PrintWriter(err));

        int exitCode = cmd.execute("unrecognized-subcommand");

        assertThatCli(exitCode, "", err.toString())
            .isFailure()
            .hasStdErrContaining("Unmatched argument at index 0");
    }

    @Test
    @DisplayName("Given all subcommands - when executed under root with --dir - then inherit parent dir correctly")
    void testSubcommandsInheritParentDir() {
        DevAgentCommand root = new DevAgentCommand();
        CommandLine cmd = commandLine(root);

        cmd.execute("--dir=" + tempDir.toString(), "status");
        StatusCommand status = cmd.getSubcommands().get("status").getCommand();
        assertThat(status.getDir()).isEqualTo(tempDir.toString());

        cmd.execute("--dir=" + tempDir.toString(), "metrics");
        MetricsCommand metrics = cmd.getSubcommands().get("metrics").getCommand();
        assertThat(metrics.getDir()).isEqualTo(tempDir.toString());

        cmd.execute("--dir=" + tempDir.toString(), "abort", "TASK-1");
        AbortCommand abort = cmd.getSubcommands().get("abort").getCommand();
        assertThat(abort.getDir()).isEqualTo(tempDir.toString());

        cmd.execute("--dir=" + tempDir.toString(), "plan", "Story");
        PlanCommand plan = cmd.getSubcommands().get("plan").getCommand();
        assertThat(plan.getDir()).isEqualTo(tempDir.toString());

        cmd.execute("--dir=" + tempDir.toString(), "logs", "TASK-1");
        LogsCommand logs = cmd.getSubcommands().get("logs").getCommand();
        assertThat(logs.getDir()).isEqualTo(tempDir.toString());

        cmd.execute("--dir=" + tempDir.toString(), "resume", "TASK-1");
        ResumeCommand resume = cmd.getSubcommands().get("resume").getCommand();
        assertThat(resume.getDir()).isEqualTo(tempDir.toString());

        cmd.execute("--dir=" + tempDir.toString(), "feature", "Story");
        FeatureCommand feature = cmd.getSubcommands().get("feature").getCommand();
        assertThat(feature.getDir()).isEqualTo(tempDir.toString());
    }

    @Test
    @DisplayName("Given repeatable -v flags before or after subcommand - when executed - then resolves exact verbosity count")
    void testVerbosityTiersBeforeAndAfterSubcommands() {
        DevAgentCommand rootBefore = new DevAgentCommand();
        CommandLine cmdBefore = commandLine(rootBefore);
        cmdBefore.execute("-vvv", "--dir=" + tempDir.toString(), "status");
        StatusCommand statusBefore = cmdBefore.getSubcommands().get("status").getCommand();
        assertThat(rootBefore.getVerbosityCount()).isEqualTo(3);
        assertThat(statusBefore.getVerbosityCount()).isEqualTo(3);
        assertThat(rootBefore.isVerbose()).isTrue();

        DevAgentCommand rootAfter = new DevAgentCommand();
        CommandLine cmdAfter = commandLine(rootAfter);
        cmdAfter.execute("--dir=" + tempDir.toString(), "status", "-vvvv");
        StatusCommand statusAfter = cmdAfter.getSubcommands().get("status").getCommand();
        assertThat(rootAfter.getVerbosityCount()).isEqualTo(4);
        assertThat(statusAfter.getVerbosityCount()).isEqualTo(4);

        DevAgentCommand rootDefault = new DevAgentCommand();
        CommandLine cmdDefault = commandLine(rootDefault);
        cmdDefault.execute("--dir=" + tempDir.toString(), "status");
        assertThat(rootDefault.getVerbosityCount()).isZero();
        assertThat(rootDefault.isVerbose()).isFalse();
    }
}
