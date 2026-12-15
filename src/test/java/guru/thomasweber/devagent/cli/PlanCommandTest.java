package guru.thomasweber.devagent.cli;

import guru.thomasweber.devagent.cognitive.CognitiveContextLoader;
import guru.thomasweber.devagent.cognitive.FullStackPlannerAiService;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.testutil.ImplementationPlanMother;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.UiEventPublisher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlanCommandTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given plan command - when executed with valid story description - then outputs generating phased plan message")
    void testPlanWithStory() {
        PlanCommand command = new PlanCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("Create order service");

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains("[dev-agent] Generating phased plan for: Create order service");
        assertThat(command.getStory()).isEqualTo("Create order service");
        assertThat(command.isYes()).isFalse();
        assertThat(command.isOffline()).isFalse();
    }

    @Test
    @DisplayName("Given plan command - when executed with --yes and --offline flags - then parses flags as true")
    void testPlanWithFlags() {
        PlanCommand command = new PlanCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("-y", "--offline", "Draft architecture");

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains("[dev-agent] Generating phased plan for: Draft architecture");
        assertThat(command.getStory()).isEqualTo("Draft architecture");
        assertThat(command.isYes()).isTrue();
        assertThat(command.isOffline()).isTrue();
    }

    @Test
    @DisplayName("Given plan command - when executed without story - then outputs warning to specify requirement or story")
    void testPlanWithoutStory() {
        PlanCommand command = new PlanCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute();

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains("[dev-agent] Please provide a requirement or story description to plan.");
    }

    @Test
    @DisplayName("Given plan command - when executed with blank story - then outputs warning to specify requirement or story")
    void testPlanWithBlankStory() {
        PlanCommand command = new PlanCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("   ");

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains("[dev-agent] Please provide a requirement or story description to plan.");
    }

    @Test
    @DisplayName("Given plan command - when executed with --help - then outputs plan subcommand usage and exit code 0")
    void testHelpOption() {
        PlanCommand command = new PlanCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--help");

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains(
            "Usage: plan",
            "[<story>]",
            "-y, --yes",
            "--offline",
            "-d, --dir, --workspace"
        );
    }

    @Test
    @DisplayName("Given plan command - when executed with --dir - then resolves workspace directory")
    void testDirectoryOption() {
        PlanCommand command = new PlanCommand();
        CommandLine cmd = new CommandLine(command);

        int exitCode = cmd.execute("--dir=" + tempDir.toString(), "-y", "--offline", "Draft architecture");

        assertThat(exitCode).isZero();
        assertThat(command.getStory()).isEqualTo("Draft architecture");
        assertThat(command.isYes()).isTrue();
        assertThat(command.isOffline()).isTrue();
        assertThat(command.getDir()).isEqualTo(tempDir.toString());
    }

    @Test
    @DisplayName("Given wired FullStackPlannerAiService - when plan executed - then invokes planner with dynamic context and prints phases")
    void testWiredPlannerExecution() {
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        when(contextLoader.load(any(), any(), eq("Add health endpoint"), any()))
            .thenReturn(CognitiveContextLoader.CognitiveContext.builder()
                .rulesContext("Use AssertJ")
                .adrs(List.of())
                .formattedAdrs("- [ADR-001]")
                .frameworkGuidance("Quarkus")
                .build());
        ImplementationPlan plan = ImplementationPlanMother.simple();
        when(planner.draftPlan("Add health endpoint", "Use AssertJ", "- [ADR-001]", "Quarkus")).thenReturn(plan);

        PlanCommand command = new PlanCommand(
            planner,
            contextLoader,
            new DevAgentConfigLoader(),
            new UiEventPublisher(null, new SecretRedactionFilter())
        );
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--dir=" + tempDir, "--yes", "Add health endpoint");

        assertThat(exitCode).isZero();
        assertThat(sw.toString())
            .contains("Implement health check endpoint")
            .contains("1. Write failing QuarkusTest")
            .contains("HealthResource.java");
        verify(planner).draftPlan(anyString(), anyString(), anyString(), anyString());

        when(planner.draftPlan("Empty plan", "Use AssertJ", "- [ADR-001]", "Quarkus")).thenReturn(null);
        when(contextLoader.load(any(), any(), eq("Empty plan"), any()))
            .thenReturn(CognitiveContextLoader.CognitiveContext.builder()
                .rulesContext("Use AssertJ")
                .adrs(List.of())
                .formattedAdrs("- [ADR-001]")
                .frameworkGuidance("Quarkus")
                .build());
        assertThat(cmd.execute("--dir=" + tempDir, "Empty plan")).isZero();

        // Missing contextLoader short-circuits even when planner is non-null
        PlanCommand partialWired = new PlanCommand(planner, null, null, null);
        assertThat(new CommandLine(partialWired).execute("--dir=" + tempDir, "Partial")).isZero();

        // Minimal plan without targetFiles/verificationSteps and non-interactive (console=null, in=null)
        ImplementationPlan minimal = ImplementationPlan.builder().summary("Minimal").phases(List.of("Step 1")).build();
        when(planner.draftPlan("Add health endpoint", "Use AssertJ", "- [ADR-001]", "Quarkus")).thenReturn(minimal);
        PlanCommand nonInteractive = new PlanCommand(planner, contextLoader, null, null);
        StringWriter nonInteractiveOut = new StringWriter();
        CommandLine nonInteractiveCmd = new CommandLine(nonInteractive);
        nonInteractiveCmd.setOut(new PrintWriter(nonInteractiveOut));
        assertThat(nonInteractiveCmd.execute("--dir=" + tempDir, "Add health endpoint")).isZero();
        assertThat(nonInteractiveOut.toString()).doesNotContain("Target files:");

        // Interactive accept ("y", "YES") vs decline ("n", EOF)
        for (String reply : List.of("y\n", "YES\n", "n\n", "")) {
            PlanCommand interactive = new PlanCommand(planner, contextLoader, null, null);
            interactive.setIn(new BufferedReader(new StringReader(reply)));
            StringWriter out = new StringWriter();
            CommandLine interactiveCmd = new CommandLine(interactive);
            interactiveCmd.setOut(new PrintWriter(out));
            assertThat(interactiveCmd.execute("--dir=" + tempDir, "Add health endpoint")).isZero();
            if ("n\n".equals(reply) || reply.isEmpty()) {
                assertThat(out.toString()).contains("[dev-agent] Plan not accepted.");
            } else {
                assertThat(out.toString()).doesNotContain("[dev-agent] Plan not accepted.");
            }
        }
    }
}
