package guru.thomasweber.devagent.cli;

import guru.thomasweber.devagent.cognitive.CognitiveContextLoader;
import guru.thomasweber.devagent.cognitive.CognitivePlanner;
import guru.thomasweber.devagent.cognitive.FullStackPlannerAiService;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.ImplementationPlanMother;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import jakarta.enterprise.event.Event;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import picocli.CommandLine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlanCommandTest {

    @TempDir
    Path tempDir;

    private static CognitiveContext sampleContext() {
        return CognitiveContext.builder()
            .rulesContext("Use AssertJ")
            .adrs(List.of())
            .formattedAdrs("- [ADR-001]")
            .frameworkGuidance("Quarkus")
            .build();
    }

    private static CognitivePlanner newCognitivePlanner(
        FullStackPlannerAiService planner,
        Event<UiEvent> uiEvents
    ) {
        return new CognitivePlanner(planner, JacksonTestFixture.objectMapper(), uiEvents);
    }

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
    @DisplayName("Given wired FullStackPlannerAiService - when plan executed with --yes - then renders phases and target files")
    void givenWiredPlanner_whenExecutedWithYes_thenPrintsPhasesAndFiles() {
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        when(contextLoader.load(any(), any(), eq("Add health endpoint"), any())).thenReturn(sampleContext());
        when(planner.draftPlan("Add health endpoint", "Use AssertJ", "- [ADR-001]", "Quarkus"))
            .thenReturn(ImplementationPlanMother.simple());

        PlanCommand command = new PlanCommand(
            newCognitivePlanner(planner, null), contextLoader, new DevAgentConfigLoader(), new RecordingCdiEvent<>()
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
        verify(planner).draftPlan("Add health endpoint", "Use AssertJ", "- [ADR-001]", "Quarkus");
    }

    @Test
    @DisplayName("Given planner returning null or missing contextLoader - when plan executed - then exits cleanly")
    void givenNullPlanOrMissingContextLoader_whenExecuted_thenExitsCleanly() {
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        when(contextLoader.load(any(), any(), eq("Empty plan"), any())).thenReturn(sampleContext());
        when(planner.draftPlan("Empty plan", "Use AssertJ", "- [ADR-001]", "Quarkus")).thenReturn(null);

        PlanCommand command = new PlanCommand(newCognitivePlanner(planner, null), contextLoader, new DevAgentConfigLoader(), null);
        CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(new StringWriter()));
        assertThat(cmd.execute("--dir=" + tempDir, "Empty plan")).isZero();

        PlanCommand partialWired = new PlanCommand(newCognitivePlanner(planner, null), null, new DevAgentConfigLoader(), null);
        CommandLine partialCmd = new CommandLine(partialWired);
        partialCmd.setOut(new PrintWriter(new StringWriter()));
        assertThat(partialCmd.execute("--dir=" + tempDir, "Partial")).isZero();
    }

    @Test
    @DisplayName("Given minimal plan without targetFiles or verificationSteps - when executed non-interactively - then omits empty sections")
    void givenMinimalPlan_whenExecutedNonInteractively_thenOmitsOptionalSections() {
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        when(contextLoader.load(any(), any(), eq("Minimal story"), any())).thenReturn(sampleContext());
        when(planner.draftPlan("Minimal story", "Use AssertJ", "- [ADR-001]", "Quarkus"))
            .thenReturn(ImplementationPlan.builder().summary("Minimal").phases(List.of("Step 1")).build());

        PlanCommand command = new PlanCommand(newCognitivePlanner(planner, null), contextLoader, new DevAgentConfigLoader(), null);
        StringWriter out = new StringWriter();
        CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(out));

        assertThat(cmd.execute("--dir=" + tempDir, "Minimal story")).isZero();
        assertThat(out.toString()).contains("Minimal").doesNotContain("Target files:");
    }

    @ParameterizedTest
    @CsvSource({"y,true", "YES,true", "n,false", "'',false"})
    @DisplayName("Given interactive stdin reply - when plan confirmation runs - then accepts or declines accordingly")
    void givenInteractiveReply_whenPlanExecuted_thenHandlesConfirmation(String reply, boolean expectedAccepted) {
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        when(contextLoader.load(any(), any(), eq("Interactive story"), any())).thenReturn(sampleContext());
        when(planner.draftPlan("Interactive story", "Use AssertJ", "- [ADR-001]", "Quarkus"))
            .thenReturn(ImplementationPlanMother.simple());

        PlanCommand command = new PlanCommand(newCognitivePlanner(planner, null), contextLoader, new DevAgentConfigLoader(), null);
        String inputText = reply.isEmpty() ? "" : reply + "\n";
        command.setIn(new BufferedReader(new StringReader(inputText)));
        StringWriter out = new StringWriter();
        CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(out));

        assertThat(cmd.execute("--dir=" + tempDir, "Interactive story")).isZero();
        if (expectedAccepted) {
            assertThat(out.toString()).doesNotContain("[dev-agent] Plan not accepted.");
        } else {
            assertThat(out.toString()).contains("[dev-agent] Plan not accepted.");
        }
    }

    @Test
    @DisplayName("Given --offline flag with local/default provider - when plan executed - then emits offline policy diagnostic and drafts plan")
    void givenOfflineFlagWithLocalProvider_whenExecuted_thenEnforcesOfflinePolicy() {
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        when(contextLoader.load(any(), any(), eq("Offline plan"), any())).thenReturn(sampleContext());
        when(planner.draftPlan(anyString(), anyString(), anyString(), anyString()))
            .thenReturn(ImplementationPlanMother.simple());

        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        PlanCommand command = new PlanCommand(
            newCognitivePlanner(planner, uiEvents), contextLoader, new DevAgentConfigLoader(), uiEvents
        );
        StringWriter out = new StringWriter();
        CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("--dir=" + tempDir, "--offline", "--yes", "Offline plan");

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("Offline mode enabled (--offline)");
        assertThat(uiEvents.events())
            .filteredOn(DiagnosticEvent.class::isInstance)
            .map(DiagnosticEvent.class::cast)
            .anyMatch(e -> e.message().contains("Offline mode enabled (--offline)"));
    }

    @Test
    @DisplayName("Given --offline flag with remote planner provider in dev-agent.yaml - when plan executed - then rejects remote provider without calling planner")
    void givenOfflineFlagWithRemoteProvider_whenExecuted_thenRefusesRemotePlanner() throws IOException {
        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              models:
                planner:
                  provider: "openai"
            """);
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);

        PlanCommand command = new PlanCommand(
            newCognitivePlanner(planner, null), contextLoader, new DevAgentConfigLoader(), new RecordingCdiEvent<>()
        );
        StringWriter err = new StringWriter();
        CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(new StringWriter()));
        cmd.setErr(new PrintWriter(err));

        int exitCode = cmd.execute("--dir=" + tempDir, "--offline", "Blocked remote plan");

        assertThat(exitCode).isEqualTo(1);
        assertThat(err.toString()).contains("Offline mode (--offline) forbids remote planner provider 'openai'");
        verify(planner, never()).draftPlan(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Given run() entrypoint and ollama offline config or empty phases - when executed - then completes cleanly")
    void givenRunEntrypointAndEmptyPlanLists_whenExecuted_thenCompletesCleanly() throws IOException {
        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              models:
                planner:
                  provider: "ollama"
            """);
        FullStackPlannerAiService planner = mock(FullStackPlannerAiService.class);
        CognitiveContextLoader contextLoader = mock(CognitiveContextLoader.class);
        when(contextLoader.load(any(), any(), eq("Empty phases"), any())).thenReturn(sampleContext());
        when(planner.draftPlan(anyString(), anyString(), anyString(), anyString()))
            .thenReturn(ImplementationPlanMother.simple().toBuilder().phases(List.of()).targetFiles(List.of()).build());

        PlanCommand command = new PlanCommand(
            newCognitivePlanner(planner, null), contextLoader, new DevAgentConfigLoader(), new RecordingCdiEvent<>()
        );
        new CommandLine(command).parseArgs("--dir=" + tempDir, "--offline", "--yes", "Empty phases");
        command.run();

        verify(planner).draftPlan(anyString(), anyString(), anyString(), anyString());
    }
}
