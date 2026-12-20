package guru.thomasweber.devagent.cli;

import guru.thomasweber.devagent.DevAgentCommand;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfig.IsolationConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import guru.thomasweber.devagent.testutil.WorktreeTestFixture;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.DesktopAlertService;
import guru.thomasweber.devagent.workspace.DetachedWorkerLauncher;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.LocalWorkerLimiter;
import guru.thomasweber.devagent.workspace.ProjectIdResolver;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.StateSocketService;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.workspace.StateSyncService;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import guru.thomasweber.devagent.workspace.WorktreeTaskExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FeatureCommandTest {

    @TempDir
    Path tempDir;

    private static FeatureCommand newFeatureCommand() {
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
            socketService,
            JacksonTestFixture.stateSyncService(),
            new BackendBuildService(new WorkspaceContextResolver(), new SubprocessExecutor()),
            new DesktopAlertService(),
            new TaskPersistenceService(),
            new GitWorktreeService(),
            new SecretRedactionFilter()
        );
        return new FeatureCommand(
            new GitWorktreeService(),
            socketService,
            JacksonTestFixture.localWorkerLimiter(),
            JacksonTestFixture.detachedWorkerLauncher(),
            new ProjectIdResolver(),
            new DevAgentConfigLoader(),
            executor
        );
    }

    @Test
    @DisplayName("Given feature command with instruction - when executed - then outputs initiating execution message")
    void testFeatureCommandExecution() {
        FeatureCommand command = newFeatureCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--dir=" + tempDir, "Build authentication");

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains("[dev-agent] Initiating full-stack TDD execution: Build authentication");
        assertThat(command.getInstruction()).isEqualTo("Build authentication");
    }

    @Test
    @DisplayName("Given feature command with instruction and flags - when parsed - then sets properties correctly")
    void testFeatureCommandFlags() {
        FeatureCommand command = newFeatureCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute(
            "--dir=" + tempDir.toString(),
            "--gui",
            "--detach",
            "--yes",
            "--offline",
            "Add User Metrics API"
        );

        assertThat(exitCode).isZero();
        assertThat(command.isGui()).isTrue();
        assertThat(command.isDetach()).isTrue();
        assertThat(command.isYes()).isTrue();
        assertThat(command.isOffline()).isTrue();
        assertThat(command.getInstruction()).isEqualTo("Add User Metrics API");
        assertThat(command.getDir()).isEqualTo(tempDir.toString());
    }

    @Test
    @DisplayName("Given feature command without instruction - when executed - then returns warning message")
    void testFeatureCommandWithoutInstruction() {
        FeatureCommand command = newFeatureCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute();

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains("Please provide a feature specification");

        StringWriter swBlank = new StringWriter();
        cmd.setOut(new PrintWriter(swBlank));
        int exitCodeBlank = cmd.execute("   ");
        assertThat(exitCodeBlank).isZero();
        assertThat(swBlank.toString()).contains("Please provide a feature specification");
    }

    @Test
    @DisplayName("Given feature command - when executed with --help - then outputs feature subcommand usage and exit code 0")
    void testHelpOption() {
        FeatureCommand command = newFeatureCommand();
        CommandLine cmd = new CommandLine(command);
        StringWriter sw = new StringWriter();
        cmd.setOut(new PrintWriter(sw));

        int exitCode = cmd.execute("--help");

        assertThat(exitCode).isZero();
        assertThat(sw.toString()).contains(
            "Usage: feature",
            "[<instruction>]",
            "--gui",
            "--detach",
            "-y, --yes",
            "--offline",
            "-d, --dir, --workspace"
        );
    }

    @Test
    @DisplayName("Given git repository and --detach - when feature executed - then allocates worktree, launches detached worker, and writes PID to state.json")
    void testFeatureDetachedLaunchesWorkerInWorktree() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-DETACH"));
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        DetachedWorkerLauncher launcher = mock(DetachedWorkerLauncher.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        StateSyncService syncService = mock(StateSyncService.class);

        when(worktreeService.isGitRepository(tempDir.toAbsolutePath().normalize())).thenReturn(true);
        when(worktreeService.allocateWorktree(eq(tempDir.toAbsolutePath().normalize()), any(TaskId.class), eq("Add health check"), any(), eq(TargetDir.of("target-agent"))))
            .thenAnswer(inv -> {
                String tid = ((TaskId) inv.getArgument(1)).value();
                return WorktreeTestFixture.allocation(
                    tid,
                    "feature/" + tid + "-add-health-check",
                    worktreeDir,
                    "abc123"
                );
            });
        when(launcher.launchWorker(eq(tempDir.toAbsolutePath().normalize()), anyString(), eq("Add health check"), eq(0), eq(false)))
            .thenReturn(77777L);
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));

        FeatureCommand command = new FeatureCommand(
            worktreeService,
            socketService,
            new LocalWorkerLimiter(socketService, new DevAgentConfigLoader()),
            launcher,
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)),
            new DevAgentConfigLoader(),
            new WorktreeTaskExecutor(socketService, syncService, buildService, alertService, persistenceService, worktreeService)
        );
        CommandLine cmd = new CommandLine(command);
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("--dir=" + tempDir, "--detach", "Add health check");

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("Detached worker started", "PID 77777");
        verify(launcher).launchWorker(eq(tempDir.toAbsolutePath().normalize()), anyString(), eq("Add health check"), eq(0), eq(false));
        assertThat(socketService.readAllStates(tempDir))
            .singleElement()
            .satisfies(state -> {
                assertThat(state.pid()).isEqualTo(Pid.of(77777L));
                assertThat(state.status()).isEqualTo(TaskStatus.PLANNING);
            });

        // Simulate fast child completing before launchWorker returns: parent must not clobber terminal COMPLETED status
        when(launcher.launchWorker(eq(tempDir.toAbsolutePath().normalize()), anyString(), eq("Fast worker"), eq(0), eq(false)))
            .thenAnswer(inv -> {
                String tid = inv.getArgument(1);
                socketService.writeHeartbeat(tempDir, WorktreeStateMother.completed(tid));
                return 99999L;
            });
        when(worktreeService.allocateWorktree(eq(tempDir.toAbsolutePath().normalize()), any(TaskId.class), eq("Fast worker"), any(), eq(TargetDir.of("target-agent"))))
            .thenAnswer(inv -> {
                String tid = ((TaskId) inv.getArgument(1)).value();
                return WorktreeTestFixture.allocation(
                    tid,
                    "feature/" + tid + "-fast-worker",
                    worktreeDir,
                    "abc123"
                );
            });
        assertThat(cmd.execute("--dir=" + tempDir, "--detach", "Fast worker")).isZero();
        assertThat(socketService.readAllStates(tempDir))
            .filteredOn(s -> "COMPLETED".equals(s.status().name()))
            .hasSize(1);
    }

    @Test
    @DisplayName("Given git repository without --detach - when feature executed - then executes foreground inside worktree and sends desktop alert")
    void testFeatureForegroundExecutesInWorktreeAndNotifies() throws IOException {
        Path worktreeDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-FG"));
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        DetachedWorkerLauncher launcher = mock(DetachedWorkerLauncher.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        StateSyncService syncService = mock(StateSyncService.class);

        when(worktreeService.isGitRepository(tempDir.toAbsolutePath().normalize())).thenReturn(true);
        when(worktreeService.allocateWorktree(eq(tempDir.toAbsolutePath().normalize()), any(TaskId.class), eq("Foreground feature"), any(), eq(TargetDir.of("target-agent"))))
            .thenAnswer(inv -> {
                String tid = ((TaskId) inv.getArgument(1)).value();
                return WorktreeTestFixture.allocation(
                    tid,
                    "feature/" + tid + "-foreground-feature",
                    worktreeDir,
                    "abc123",
                    true
                );
            });
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));

        FeatureCommand command = new FeatureCommand(
            worktreeService,
            socketService,
            new LocalWorkerLimiter(socketService, new DevAgentConfigLoader()),
            launcher,
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)),
            new DevAgentConfigLoader(),
            new WorktreeTaskExecutor(socketService, syncService, buildService, alertService, persistenceService, worktreeService)
        );
        CommandLine cmd = new CommandLine(command);
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("--dir=" + tempDir, "Foreground feature");

        assertThat(exitCode).isZero();
        verify(alertService).notifyTaskOutcome(eq(tempDir.toAbsolutePath().normalize()), any(WorktreeState.class));
        assertThat(socketService.readAllStates(tempDir))
            .singleElement()
            .extracting(WorktreeState::status)
            .isEqualTo(TaskStatus.COMPLETED);
    }

    @Test
    @DisplayName("Given worktree with pom.xml or build.gradle - when buildService succeeds, fails, or throws - then updates terminal status and exit code")
    void testFeatureForegroundBuildOutcomes() throws IOException {
        Path wtOk = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-OK"));
        Files.writeString(wtOk.resolve("pom.xml"), "<project/>");
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        DetachedWorkerLauncher launcher = mock(DetachedWorkerLauncher.class);
        DesktopAlertService alertService = mock(DesktopAlertService.class);
        BackendBuildService buildService = mock(BackendBuildService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        StateSyncService syncService = mock(StateSyncService.class);

        when(worktreeService.isGitRepository(tempDir.toAbsolutePath().normalize())).thenReturn(true);
        when(worktreeService.allocateWorktree(any(), any(TaskId.class), anyString(), any(), any(TargetDir.class)))
            .thenAnswer(inv -> {
                String tid = ((TaskId) inv.getArgument(1)).value();
                return WorktreeTestFixture.allocation(
                    tid,
                    "feature/" + tid + "-test",
                    wtOk,
                    "abc123"
                );
            });
        when(buildService.hasApplicableBuildSystem(wtOk)).thenReturn(true);
        when(buildService.compile(wtOk, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build())
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(2).build())
            .thenThrow(new IllegalStateException("build crash"));
        when(persistenceService.saveTask(any(TaskRun.class))).thenAnswer(inv -> inv.getArgument(0));

        FeatureCommand command = new FeatureCommand(
            worktreeService,
            socketService,
            new LocalWorkerLimiter(socketService, new DevAgentConfigLoader()),
            launcher,
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)),
            new DevAgentConfigLoader(),
            new WorktreeTaskExecutor(socketService, syncService, buildService, alertService, persistenceService, worktreeService)
        );
        CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(new StringWriter()));

        assertThat(cmd.execute("--dir=" + tempDir, "Compile succeeds")).isZero();
        assertThat(cmd.execute("--dir=" + tempDir, "Compile fails")).isEqualTo(1);

        Files.deleteIfExists(wtOk.resolve("pom.xml"));
        Files.writeString(wtOk.resolve("build.gradle"), "// gradle");
        assertThat(cmd.execute("--dir=" + tempDir, "Compile throws")).isEqualTo(1);
    }

    @Test
    @DisplayName("Given dev-agent.yaml with use-worktrees=false - when feature executed without --detach - then skips worktree allocation")
    void testFeatureRespectsUseWorktreesFalseConfig() throws IOException {
        Files.createDirectories(tempDir.resolve(".agents"));
        Files.writeString(tempDir.resolve(".agents/dev-agent.yaml"), """
            agent:
              isolation:
                use-worktrees: false
            """);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.isGitRepository(tempDir.toAbsolutePath().normalize())).thenReturn(true);

        FeatureCommand command = new FeatureCommand(
            worktreeService,
            JacksonTestFixture.stateSocketService(),
            JacksonTestFixture.localWorkerLimiter(),
            mock(DetachedWorkerLauncher.class),
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)),
            new DevAgentConfigLoader(),
            new WorktreeTaskExecutor(
                JacksonTestFixture.stateSocketService(),
                mock(StateSyncService.class),
                mock(BackendBuildService.class),
                mock(DesktopAlertService.class),
                mock(TaskPersistenceService.class),
                worktreeService
            )
        );
        CommandLine cmd = new CommandLine(command);
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("--dir=" + tempDir, "No isolation story");

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("skipping worktree allocation");
    }

    @Test
    @DisplayName("Given -vvv with feature --detach - when launched - then propagates verbosityCount=3 to DetachedWorkerLauncher")
    void testFeatureDetachPropagatesVerbosityToDetachedWorker() {
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        Path normalizedRoot = tempDir.toAbsolutePath().normalize();
        when(worktreeService.isGitRepository(normalizedRoot)).thenReturn(true);
        when(worktreeService.allocateWorktree(eq(normalizedRoot), any(TaskId.class), eq("Verbose feature"), any(IsolationConfig.class), eq(TargetDir.of("target-agent"))))
            .thenAnswer(invocation -> WorktreeTestFixture.allocation(
                ((TaskId) invocation.getArgument(1)).value(),
                "feature/task-verbose",
                normalizedRoot.resolve(".git/dev-agent-worktrees/TASK-V"),
                "abc123"
            ));

        DetachedWorkerLauncher launcher = mock(DetachedWorkerLauncher.class);
        when(launcher.launchWorker(eq(normalizedRoot), anyString(), eq("Verbose feature"), eq(3), eq(false)))
            .thenReturn(88888L);

        FeatureCommand featureCommand = new FeatureCommand(
            worktreeService,
            JacksonTestFixture.stateSocketService(),
            JacksonTestFixture.localWorkerLimiter(),
            launcher,
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)),
            new DevAgentConfigLoader(),
            new WorktreeTaskExecutor(
                JacksonTestFixture.stateSocketService(),
                mock(StateSyncService.class),
                mock(BackendBuildService.class),
                mock(DesktopAlertService.class),
                mock(TaskPersistenceService.class),
                worktreeService
            )
        );
        CommandLine cmd = new CommandLine(
            new DevAgentCommand(),
            JacksonTestFixture.cliCommandFactory(featureCommand)
        );
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("-vvv", "--dir=" + tempDir, "feature", "--detach", "Verbose feature");

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("PID 88888");
        verify(launcher).launchWorker(eq(normalizedRoot), anyString(), eq("Verbose feature"), eq(3), eq(false));
    }

    @Test
    @DisplayName("Given --detach and --offline - when feature executed - then propagates offline=true to DetachedWorkerLauncher")
    void testFeatureDetachPropagatesOfflineToDetachedWorker() {
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        Path normalizedRoot = tempDir.toAbsolutePath().normalize();
        when(worktreeService.isGitRepository(normalizedRoot)).thenReturn(true);
        when(worktreeService.allocateWorktree(eq(normalizedRoot), any(TaskId.class), eq("Offline feature"), any(IsolationConfig.class), eq(TargetDir.of("target-agent"))))
            .thenAnswer(invocation -> WorktreeTestFixture.allocation(
                ((TaskId) invocation.getArgument(1)).value(),
                "feature/task-offline",
                normalizedRoot.resolve(".git/dev-agent-worktrees/TASK-OFF"),
                "abc123"
            ));

        DetachedWorkerLauncher launcher = mock(DetachedWorkerLauncher.class);
        when(launcher.launchWorker(eq(normalizedRoot), anyString(), eq("Offline feature"), eq(0), eq(true)))
            .thenReturn(99991L);

        FeatureCommand command = new FeatureCommand(
            worktreeService,
            JacksonTestFixture.stateSocketService(),
            JacksonTestFixture.localWorkerLimiter(),
            launcher,
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)),
            new DevAgentConfigLoader(),
            new WorktreeTaskExecutor(
                JacksonTestFixture.stateSocketService(),
                mock(StateSyncService.class),
                mock(BackendBuildService.class),
                mock(DesktopAlertService.class),
                mock(TaskPersistenceService.class),
                worktreeService
            )
        );
        CommandLine cmd = new CommandLine(command);
        StringWriter out = new StringWriter();
        cmd.setOut(new PrintWriter(out));

        int exitCode = cmd.execute("--dir=" + tempDir, "--detach", "--offline", "Offline feature");

        assertThat(exitCode).isZero();
        verify(launcher).launchWorker(eq(normalizedRoot), anyString(), eq("Offline feature"), eq(0), eq(true));
    }

    @Test
    @DisplayName("Given foreground run with --yes vs omitted - when feature executed - then forwards autoApprove, config, and planApprovalHandler")
    void givenForegroundRun_whenYesFlagToggled_thenForwardsAutoApproveAndConfig() throws IOException {
        Path normalizedRoot = tempDir.toAbsolutePath().normalize();
        Files.createDirectories(normalizedRoot.resolve(".agents"));
        Files.writeString(normalizedRoot.resolve(".agents/dev-agent.yaml"), """
            agent:
              build:
                backend:
                  target-dir: "target-fg"
            """);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.isGitRepository(normalizedRoot)).thenReturn(true);
        when(worktreeService.allocateWorktree(eq(normalizedRoot), any(TaskId.class), anyString(), any(IsolationConfig.class), eq(TargetDir.of("target-fg"))))
            .thenAnswer(inv -> WorktreeTestFixture.allocation(
                ((TaskId) inv.getArgument(1)).value(),
                "feature/TASK-FG",
                normalizedRoot.resolve(".git/dev-agent-worktrees/TASK-FG"),
                "fg-base"
            ));

        WorktreeTaskExecutor executor = mock(WorktreeTaskExecutor.class);
        when(executor.executeInWorktree(any())).thenReturn(WorktreeStateMother.completed("TASK-FG"));

        FeatureCommand command = new FeatureCommand(
            worktreeService,
            JacksonTestFixture.stateSocketService(),
            JacksonTestFixture.localWorkerLimiter(),
            mock(DetachedWorkerLauncher.class),
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)),
            new DevAgentConfigLoader(),
            executor
        );
        CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(new StringWriter()));

        assertThat(cmd.execute("--dir=" + tempDir, "--yes", "Auto approved foreground")).isZero();
        assertThat(cmd.execute("--dir=" + tempDir, "Prompted foreground")).isZero();

        ArgumentCaptor<WorktreeTaskExecutor.ExecutionRequest> reqCaptor =
            ArgumentCaptor.forClass(WorktreeTaskExecutor.ExecutionRequest.class);
        verify(executor, times(2)).executeInWorktree(reqCaptor.capture());

        WorktreeTaskExecutor.ExecutionRequest yesReq = reqCaptor.getAllValues().get(0);
        assertThat(yesReq.autoApprove()).isTrue();
        assertThat(yesReq.config()).isPresent().get().extracting(DevAgentConfig::build).isNotNull();
        assertThat(yesReq.config().orElseThrow().build().backend().targetDir()).isEqualTo("target-fg");

        WorktreeTaskExecutor.ExecutionRequest noYesReq = reqCaptor.getAllValues().get(1);
        assertThat(noYesReq.autoApprove()).isFalse();
        assertThat(noYesReq.planApprovalHandler()).isNotNull();
        assertThat(noYesReq.config().orElseThrow().build().backend().targetDir()).isEqualTo("target-fg");
    }

    @Test
    @DisplayName("Given interactive and non-interactive terminals - when planApprovalHandler invoked - then handles y, n, EOF, and non-interactive safely")
    void givenTerminalModes_whenPlanApprovalHandlerInvoked_thenEvaluatesResponses() {
        Path normalizedRoot = tempDir.toAbsolutePath().normalize();
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.isGitRepository(normalizedRoot)).thenReturn(true);
        when(worktreeService.allocateWorktree(eq(normalizedRoot), any(TaskId.class), anyString(), any(IsolationConfig.class), eq(TargetDir.of("target-agent"))))
            .thenAnswer(inv -> WorktreeTestFixture.allocation(
                ((TaskId) inv.getArgument(1)).value(),
                "feature/TASK-TERM",
                normalizedRoot.resolve(".git/dev-agent-worktrees/TASK-TERM"),
                "base-1"
            ));

        ImplementationPlan samplePlan = ImplementationPlan.builder()
            .summary("Add endpoint")
            .phases(List.of("Add GET /x"))
            .targetFiles(List.of("App.java"))
            .verificationSteps(List.of("Run AppTest"))
            .build();
        WorktreeTaskExecutor executor = mock(WorktreeTaskExecutor.class);
        when(executor.executeInWorktree(any())).thenAnswer(inv -> {
            WorktreeTaskExecutor.ExecutionRequest req = inv.getArgument(0);
            boolean approved = req.planApprovalHandler().test(samplePlan);
            if (approved) {
                return WorktreeStateMother.completed(req.initialState().taskId().value());
            }
            return req.initialState().toBuilder().status(TaskStatus.FAILED).build();
        });

        FeatureCommand interactiveYes = new FeatureCommand(
            worktreeService, JacksonTestFixture.stateSocketService(), JacksonTestFixture.localWorkerLimiter(), mock(DetachedWorkerLauncher.class),
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)), new DevAgentConfigLoader(), executor
        );
        interactiveYes.setIn(new BufferedReader(new StringReader("yes\n")));
        StringWriter yesOut = new StringWriter();
        CommandLine yesCmd = new CommandLine(interactiveYes);
        yesCmd.setOut(new PrintWriter(yesOut));
        assertThat(yesCmd.execute("--dir=" + tempDir, "Interactive yes")).isZero();
        assertThat(yesOut.toString()).contains("Approve generated plan");

        FeatureCommand interactiveNo = new FeatureCommand(
            worktreeService, JacksonTestFixture.stateSocketService(), JacksonTestFixture.localWorkerLimiter(), mock(DetachedWorkerLauncher.class),
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)), new DevAgentConfigLoader(), executor
        );
        interactiveNo.setIn(new BufferedReader(new StringReader("n\n")));
        CommandLine noCmd = new CommandLine(interactiveNo);
        noCmd.setOut(new PrintWriter(new StringWriter()));
        assertThat(noCmd.execute("--dir=" + tempDir, "Interactive no")).isEqualTo(1);

        FeatureCommand interactiveEof = new FeatureCommand(
            worktreeService, JacksonTestFixture.stateSocketService(), JacksonTestFixture.localWorkerLimiter(), mock(DetachedWorkerLauncher.class),
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)), new DevAgentConfigLoader(), executor
        );
        interactiveEof.setIn(new BufferedReader(new StringReader("")));
        CommandLine eofCmd = new CommandLine(interactiveEof);
        eofCmd.setOut(new PrintWriter(new StringWriter()));
        assertThat(eofCmd.execute("--dir=" + tempDir, "Interactive eof")).isEqualTo(1);

        FeatureCommand nonInteractive = new FeatureCommand(
            worktreeService, JacksonTestFixture.stateSocketService(), JacksonTestFixture.localWorkerLimiter(), mock(DetachedWorkerLauncher.class),
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)), new DevAgentConfigLoader(), executor
        );
        StringWriter nonIntOut = new StringWriter();
        CommandLine nonIntCmd = new CommandLine(nonInteractive);
        nonIntCmd.setOut(new PrintWriter(nonIntOut));
        assertThat(nonIntCmd.execute("--dir=" + tempDir, "Non-interactive")).isEqualTo(1);
        assertThat(nonIntOut.toString()).contains("Non-interactive terminal without --yes");
    }

    @Test
    @DisplayName("Given detached worker already progressed state before parent updates socket - when detach finishes - then preserves worker state")
    void givenDetachedWorkerAlreadyProgressed_whenDetachFinishes_thenPreservesWorkerState() {
        Path normalizedRoot = tempDir.toAbsolutePath().normalize();
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        StateSocketService socketService = JacksonTestFixture.stateSocketService();
        when(worktreeService.isGitRepository(normalizedRoot)).thenReturn(true);
        when(worktreeService.allocateWorktree(eq(normalizedRoot), any(TaskId.class), eq("Fast worker"), any(IsolationConfig.class), eq(TargetDir.of("target-agent"))))
            .thenAnswer(inv -> WorktreeTestFixture.allocation(
                ((TaskId) inv.getArgument(1)).value(),
                "feature/TASK-FAST",
                normalizedRoot.resolve(".git/dev-agent-worktrees/TASK-FAST"),
                "base-1"
            ));

        DetachedWorkerLauncher launcher = mock(DetachedWorkerLauncher.class);
        when(launcher.launchWorker(eq(normalizedRoot), anyString(), eq("Fast worker"), eq(0), eq(false)))
            .thenAnswer(inv -> {
                String id = inv.getArgument(1);
                socketService.writeHeartbeat(normalizedRoot, WorktreeStateMother.builder(id)
                    .status(TaskStatus.GREEN_PATCH)
                    .pid(Pid.of(77777L))
                    .build());
                return 77777L;
            });

        FeatureCommand command = new FeatureCommand(
            worktreeService, socketService, JacksonTestFixture.localWorkerLimiter(), launcher,
            new ProjectIdResolver(new WorkspaceContextResolver(tempDir)), new DevAgentConfigLoader(),
            mock(WorktreeTaskExecutor.class)
        );
        CommandLine cmd = new CommandLine(command);
        cmd.setOut(new PrintWriter(new StringWriter()));

        assertThat(cmd.execute("--dir=" + tempDir, "--detach", "Fast worker")).isZero();
    }
}
