package guru.thomasweber.devagent.testutil;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import guru.thomasweber.devagent.cli.AbortCommand;
import guru.thomasweber.devagent.cli.DoctorCommand;
import guru.thomasweber.devagent.cli.FeatureCommand;
import guru.thomasweber.devagent.cli.LogsCommand;
import guru.thomasweber.devagent.cli.ResumeCommand;
import guru.thomasweber.devagent.cli.StatusCommand;
import guru.thomasweber.devagent.cli.WorkerCommand;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.DatabaseMaintenanceService;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.orchestration.FeatureLifecycleCoordinator;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.CrashRecoveryDetector;
import guru.thomasweber.devagent.workspace.DesktopAlertService;
import guru.thomasweber.devagent.workspace.DetachedWorkerLauncher;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.LocalWorkerLimiter;
import guru.thomasweber.devagent.workspace.MarkdownParserService;
import guru.thomasweber.devagent.workspace.OrphanWorktreePruner;
import guru.thomasweber.devagent.workspace.ProjectIdResolver;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.StateSocketService;
import guru.thomasweber.devagent.workspace.StateSyncService;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import guru.thomasweber.devagent.workspace.ToolchainDoctorService;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import guru.thomasweber.devagent.workspace.WorktreeTaskExecutor;
import picocli.CommandLine;

/**
 * Centralized Jackson fixture for non-CDI Level 1 unit tests (ADR-015).
 */
public final class JacksonTestFixture {

    private JacksonTestFixture() {
    }

    public static ObjectMapper objectMapper() {
        return new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public static StateSocketService stateSocketService() {
        return stateSocketService(new SecretRedactionFilter());
    }

    public static StateSocketService stateSocketService(SecretRedactionFilter secretFilter) {
        return new StateSocketService(objectMapper(), secretFilter);
    }

    public static StateSyncService stateSyncService() {
        return stateSyncService(new WorkspaceContextResolver(), new SecretRedactionFilter(), new TaskPersistenceService());
    }

    public static StateSyncService stateSyncService(
        WorkspaceContextResolver workspaceResolver,
        SecretRedactionFilter secretFilter,
        TaskPersistenceService persistenceService
    ) {
        return new StateSyncService(
            workspaceResolver,
            secretFilter,
            persistenceService,
            new MarkdownParserService(),
            stateSocketService(secretFilter)
        );
    }

    public static DetachedWorkerLauncher detachedWorkerLauncher() {
        return new DetachedWorkerLauncher(stateSocketService());
    }

    public static LocalWorkerLimiter localWorkerLimiter() {
        return new LocalWorkerLimiter(stateSocketService(), new DevAgentConfigLoader());
    }

    public static CommandLine.IFactory cliCommandFactory(Object... overrides) {
        return new CommandLine.IFactory() {
            @Override
            public <K> K create(Class<K> cls) throws Exception {
                for (Object override : overrides) {
                    if (cls.isInstance(override)) {
                        return cls.cast(override);
                    }
                }
                StateSocketService socketService = stateSocketService();
                if (cls == StatusCommand.class) {
                    return cls.cast(new StatusCommand(socketService, new MarkdownParserService(), objectMapper()));
                }
                if (cls == LogsCommand.class) {
                    return cls.cast(new LogsCommand(socketService, new SecretRedactionFilter()));
                }
                if (cls == DoctorCommand.class) {
                    SubprocessExecutor subprocessExecutor = new SubprocessExecutor();
                    return cls.cast(new DoctorCommand(
                        new ToolchainDoctorService(subprocessExecutor),
                        new OrphanWorktreePruner(socketService, subprocessExecutor),
                        new DatabaseMaintenanceService(),
                        objectMapper()
                    ));
                }
                if (cls == AbortCommand.class) {
                    return cls.cast(new AbortCommand(
                        socketService,
                        new GitWorktreeService(),
                        new TaskPersistenceService(),
                        new ProjectIdResolver(),
                        stateSyncService()
                    ));
                }
                if (cls == ResumeCommand.class) {
                    return cls.cast(new ResumeCommand(
                        new CrashRecoveryDetector(),
                        new ProjectIdResolver(),
                        new TaskPersistenceService(),
                        new WorkspaceContextResolver(),
                        detachedWorkerLauncher(),
                        socketService
                    ));
                }
                WorktreeTaskExecutor executor = new WorktreeTaskExecutor(
                    socketService,
                    stateSyncService(),
                    new BackendBuildService(new WorkspaceContextResolver(), new SubprocessExecutor()),
                    new DesktopAlertService(),
                    new TaskPersistenceService(),
                    new GitWorktreeService(),
                    new SecretRedactionFilter()
                );
                if (cls == FeatureCommand.class) {
                    return cls.cast(new FeatureCommand(
                        new GitWorktreeService(),
                        socketService,
                        localWorkerLimiter(),
                        detachedWorkerLauncher(),
                        new ProjectIdResolver(),
                        new DevAgentConfigLoader(),
                        new FeatureLifecycleCoordinator(executor)
                    ));
                }
                if (cls == WorkerCommand.class) {
                    return cls.cast(new WorkerCommand(
                        socketService,
                        new ProjectIdResolver(),
                        new DevAgentConfigLoader(),
                        new FeatureLifecycleCoordinator(executor)
                    ));
                }
                return CommandLine.defaultFactory().create(cls);
            }
        };
    }
}
