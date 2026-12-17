package guru.thomasweber.devagent.cli;

import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.ChatMessage;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorkerProcess;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.ProjectIdResolver;
import guru.thomasweber.devagent.workspace.StateSocketService;
import guru.thomasweber.devagent.workspace.StateSyncService;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;


@Dependent
@Unremovable
@Command(
    name = "abort",
    description = "Aborts an active background worker task and cleanly unlinks its worktree",
    mixinStandardHelpOptions = true
)
public class AbortCommand extends BaseTaskCommand {

    @Option(names = {"--delete-branch"}, description = "Delete the task feature branch after unlinking the worktree")
    private boolean deleteBranch;

    private final StateSocketService socketService;
    private final GitWorktreeService worktreeService;
    private final TaskPersistenceService persistenceService;
    private final ProjectIdResolver projectResolver;
    private final StateSyncService stateSyncService;

    @Inject
    public AbortCommand(
        StateSocketService socketService,
        GitWorktreeService worktreeService,
        TaskPersistenceService persistenceService,
        ProjectIdResolver projectResolver,
        StateSyncService stateSyncService
    ) {
        this.socketService = socketService;
        this.worktreeService = worktreeService;
        this.persistenceService = persistenceService;
        this.projectResolver = projectResolver;
        this.stateSyncService = stateSyncService;
    }

    @Override
    public void run() {
        PrintWriter out = getOut();
        if (taskId.isBlank()) {
            out.println("[dev-agent] Please specify a Task ID to abort.");
            return;
        }

        String trimmedId = taskId.trim();
        WorkspaceContextResolver resolver = getWorkspaceContextResolver();
        Path repoRoot = resolver.resolveRepoRoot();
        socketService.resolveStateFile(repoRoot, trimmedId);

        out.println("[dev-agent] Aborting background task: " + trimmedId);

        Optional<WorktreeState> socketOpt = socketService.readState(repoRoot, trimmedId);
        ProjectId projectId = projectResolver.resolveForPath(repoRoot);
        TaskId safeTaskId = TaskId.of(trimmedId);
        Optional<TaskRun> persistedOpt = findPersistedSafely(projectId, safeTaskId);

        Optional<WorkerProcess> processOpt = socketOpt
            .flatMap(WorkerProcess::fromState)
            .or(() -> persistedOpt.flatMap(run -> WorkerProcess.fromPid(run.pid().value())));
        processOpt.ifPresent(process -> process.terminateGracefully(Duration.ofMillis(100)));

        if (socketOpt.isPresent()) {
            WorktreeState aborted = socketOpt.get().toBuilder()
                .status(TaskStatus.ABORTED)
                .updatedAt(Instant.now())
                .lastMessage(ChatMessage.of("Task aborted by user"))
                .build();
            socketService.writeHeartbeat(repoRoot, aborted);
        }

        Optional<TaskRun> abortedRunOpt = Optional.empty();
        if (persistedOpt.isPresent()) {
            TaskRun abortedRun = abortedRunFromPersisted(persistedOpt.get());
            saveAbortedTaskSafely(abortedRun);
            abortedRunOpt = Optional.of(abortedRun);
        } else if (socketOpt.isPresent()) {
            abortedRunOpt = Optional.of(abortedRunFromSocket(projectId, safeTaskId, socketOpt.get()));
        }
        abortedRunOpt.ifPresent(abortedRun -> syncAbortJournalSafely(repoRoot, abortedRun));

        String branch = socketOpt.map(state -> state.branch().value())
            .orElseGet(() -> persistedOpt.map(run -> run.branch().value()).orElse(""));
        worktreeService.removeWorktree(repoRoot, trimmedId, deleteBranch, branch);
    }

    private TaskRun abortedRunFromPersisted(TaskRun persisted) {
        return persisted.toBuilder()
            .status(TaskStatus.ABORTED)
            .currentPhase(TaskStatus.ABORTED.name())
            .updatedAt(Instant.now())
            .build();
    }

    private TaskRun abortedRunFromSocket(ProjectId projectId, TaskId taskId, WorktreeState socketState) {
        return TaskRun.builder()
            .projectId(projectId)
            .taskId(taskId)
            .status(TaskStatus.ABORTED)
            .currentPhase(TaskStatus.ABORTED.name())
            .branch(socketState.branch())
            .pid(socketState.pid())
            .createdAt(socketState.startedAt())
            .updatedAt(Instant.now())
            .build();
    }

    private Optional<TaskRun> findPersistedSafely(ProjectId projectId, TaskId targetTaskId) {
        try {
            return persistenceService.findByProjectAndTask(projectId, targetTaskId);
        } catch (RuntimeException _) {
            return Optional.empty();
        }
    }

    private void saveAbortedTaskSafely(TaskRun abortedRun) {
        try {
            persistenceService.saveTask(abortedRun);
        } catch (RuntimeException _) {
            // Persistence fallback when DB runtime is inactive
        }
    }

    private void syncAbortJournalSafely(Path repoRoot, TaskRun abortedRun) {
        try {
            stateSyncService.projectToMarkdown(repoRoot, abortedRun);
        } catch (RuntimeException _) {
            // Best-effort Markdown journal projection on abort
        }
    }

    public boolean isDeleteBranch() {
        return deleteBranch;
    }
}
