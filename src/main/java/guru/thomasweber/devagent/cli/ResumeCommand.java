package guru.thomasweber.devagent.cli;

import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.ChatMessage;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.WorkerProcess;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.workspace.CrashRecoveryDetector;
import guru.thomasweber.devagent.workspace.DetachedWorkerLauncher;
import guru.thomasweber.devagent.workspace.ProjectIdResolver;
import guru.thomasweber.devagent.workspace.StateSocketService;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import guru.thomasweber.devagent.workspace.WorktreeLayout;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;

import static java.util.Objects.nonNull;

@Dependent
@Unremovable
@Command(
    name = "resume",
    description = "Resumes an interrupted task from its last persisted checkpoint",
    mixinStandardHelpOptions = true
)
public class ResumeCommand extends BaseTaskCommand implements Callable<Integer> {

    private static final String RESUMING_TASK_PREFIX = "[dev-agent] Resuming task: ";
    private static final String RESUMPTION_ABORTED = "[dev-agent] Resumption aborted.";
    private static final String CANNOT_RESUME_PREFIX = "[dev-agent] Cannot resume ";

    @Option(names = {"--detach"}, description = "Re-launch the resumed task as a detached background worker")
    private boolean detach;

    private final CrashRecoveryDetector crashDetector;
    private final ProjectIdResolver projectResolver;
    private final TaskPersistenceService persistenceService;
    private final WorkspaceContextResolver workspaceResolver;
    private final DetachedWorkerLauncher workerLauncher;
    private final StateSocketService socketService;

    @Inject
    public ResumeCommand(
        CrashRecoveryDetector crashDetector,
        ProjectIdResolver projectResolver,
        TaskPersistenceService persistenceService,
        WorkspaceContextResolver workspaceResolver,
        DetachedWorkerLauncher workerLauncher,
        StateSocketService socketService
    ) {
        this.crashDetector = crashDetector;
        this.projectResolver = projectResolver;
        this.persistenceService = persistenceService;
        this.workspaceResolver = workspaceResolver;
        this.workerLauncher = workerLauncher;
        this.socketService = socketService;
    }

    @Override
    public void run() {
        call();
    }

    @Override
    public Integer call() {
        PrintWriter out = getOut();
        PrintWriter err = getErr();

        if (taskId.isBlank()) {
            return handleAutoResume(out);
        }
        return handleExplicitResume(out, err, taskId.trim());
    }

    private Integer handleAutoResume(PrintWriter out) {
        Path repoRoot = resolveEffectiveRepoRoot();
        ProjectId projectId = resolveEffectiveProjectId(repoRoot);
        List<TaskRun> candidates = crashDetector.findAllResumableTasks(projectId);

        if (candidates.isEmpty()) {
            out.println("[dev-agent] No interrupted or crashed tasks found for this project. Please specify a task ID to resume.");
            return 0;
        }

        if (candidates.size() == 1) {
            return promptSingleCandidate(out, candidates.getFirst());
        }

        return promptMultiCandidates(out, candidates);
    }

    private Integer promptSingleCandidate(PrintWriter out, TaskRun task) {
        String phase = task.currentPhase().isBlank() ? task.status().name() : task.currentPhase();
        out.println("[dev-agent] Found interrupted task " + task.taskId() + " in phase [" + phase + "].");

        if (!isInteractive()) {
            out.println("[dev-agent] Non-interactive environment detected. Run 'dev-agent resume " + task.taskId() + "' to resume.");
            return 0;
        }

        out.print("Resume this task? [y/N]: ");
        out.flush();
        try {
            String line = getIn().readLine();
            if (nonNull(line) && line.trim().equalsIgnoreCase("y")) {
                out.println(RESUMING_TASK_PREFIX + task.taskId());
                return 0;
            }
        } catch (IOException _) {
            // Fall through to aborted
        }
        out.println(RESUMPTION_ABORTED);
        return 1;
    }

    private Integer promptMultiCandidates(PrintWriter out, List<TaskRun> candidates) {
        out.println("[dev-agent] Found " + candidates.size() + " interrupted tasks:");
        for (int i = 0; i < candidates.size(); i++) {
            TaskRun t = candidates.get(i);
            out.println("  [" + (i + 1) + "] " + t.taskId() + " (Phase: " + t.currentPhase() + ", Updated: " + t.updatedAt() + ")");
        }

        if (!isInteractive()) {
            out.println("[dev-agent] Non-interactive environment detected. Please specify a task ID to resume.");
            return 0;
        }

        return promptSelection(out, candidates);
    }

    private Integer promptSelection(PrintWriter out, List<TaskRun> candidates) {
        out.print("Select task to resume [1-" + candidates.size() + "] or 'q' to abort: ");
        out.flush();
        try {
            String line = getIn().readLine();
            if (nonNull(line) && !line.trim().equalsIgnoreCase("q")) {
                int idx = Integer.parseInt(line.trim()) - 1;
                if (idx >= 0 && idx < candidates.size()) {
                    out.println(RESUMING_TASK_PREFIX + candidates.get(idx).taskId());
                    return 0;
                }
                out.println("[dev-agent] Invalid selection.");
                return 1;
            }
        } catch (Exception _) {
            // Fall through to aborted
        }
        out.println(RESUMPTION_ABORTED);
        return 1;
    }

    private Integer handleExplicitResume(PrintWriter out, PrintWriter err, String targetTaskId) {
        Path repoRoot = resolveEffectiveRepoRoot();
        ProjectId projectId = resolveEffectiveProjectId(repoRoot);
        Optional<TaskRun> taskOpt = persistenceService.findByProjectAndTask(projectId, targetTaskId);

        if (taskOpt.isEmpty()) {
            err.println("[dev-agent] Task not found: " + targetTaskId);
            return 1;
        }

        TaskRun task = taskOpt.get();
        Optional<String> validationError = validateTaskEligibility(repoRoot, task, targetTaskId);
        if (validationError.isPresent()) {
            err.println(CANNOT_RESUME_PREFIX + targetTaskId + ": " + validationError.get());
            return 1;
        }

        if (detach) {
            String story = Objects.toString(task.userStory(), "");
            int verbosityCount = getVerbosityCount();
            long pid = verbosityCount > 0
                ? workerLauncher.launchWorker(repoRoot, targetTaskId, story, verbosityCount)
                : workerLauncher.launchWorker(repoRoot, targetTaskId, story);
            WorkerProcess workerProcess = WorkerProcess.of(pid);
            WorktreeState resumedState = socketService.readState(repoRoot, targetTaskId)
                .map(existing -> existing.toBuilder()
                    .pid(Pid.of(workerProcess.pid()))
                    .pidStartedAt(workerProcess.startedAt().orElse(Instant.EPOCH))
                    .updatedAt(Instant.now())
                    .lastMessage(ChatMessage.of("Resumed detached worker"))
                    .build())
                .orElseGet(() -> {
                    TaskId safeTaskId = TaskId.of(targetTaskId);
                    BranchName branchName = task.branch().isBlank()
                        ? BranchName.forTask(safeTaskId)
                        : BranchName.of(task.branch());
                    return WorktreeState.builder()
                        .taskId(safeTaskId)
                        .projectId(parseProjectId(task.projectId()))
                        .status(task.status())
                        .pid(Pid.of(workerProcess.pid()))
                        .pidStartedAt(workerProcess.startedAt().orElse(Instant.EPOCH))
                        .branch(branchName)
                        .worktreePath(resolveEffectiveWorktreeDir(repoRoot, targetTaskId))
                        .startedAt(task.createdAt())
                        .updatedAt(Instant.now())
                        .lastMessage(ChatMessage.of("Resumed detached worker"))
                        .build();
                });
            socketService.writeHeartbeat(repoRoot, resumedState);
            persistenceService.saveTask(task.toBuilder().pid(pid).updatedAt(Instant.now()).build());
            out.println(RESUMING_TASK_PREFIX + targetTaskId + " (PID " + pid + ")");
            return 0;
        }

        out.println(RESUMING_TASK_PREFIX + targetTaskId);
        return 0;
    }

    private static ProjectId parseProjectId(String raw) {
        if (raw.isBlank()) {
            return ProjectId.fromCoordinate("unknown");
        }
        try {
            return ProjectId.fromString(raw);
        } catch (IllegalArgumentException _) {
            return ProjectId.fromCoordinate(raw);
        }
    }

    private Optional<String> validateTaskEligibility(Path repoRoot, TaskRun task, String targetTaskId) {
        if (task.status().isTerminal()) {
            return Optional.of("Task has already completed with status " + task.status());
        }
        long pid = task.pid();
        if (isProcessStillRunning(repoRoot, targetTaskId, pid)) {
            return Optional.of("Process (PID " + pid + ") is still actively running.");
        }
        Path worktreeDir = resolveEffectiveWorktreeDir(repoRoot, targetTaskId);
        if (Files.isDirectory(worktreeDir)) {
            return Optional.empty();
        }
        return Optional.of("Worktree directory .git/dev-agent-worktrees/" + targetTaskId + " is missing.");
    }

    private boolean isProcessStillRunning(Path repoRoot, String targetTaskId, long pid) {
        if (pid <= 0) {
            return false;
        }
        Optional<WorktreeState> socketOpt = socketService.readState(repoRoot, targetTaskId);
        if (socketOpt.isPresent()) {
            return WorkerProcess.fromState(socketOpt.get())
                .map(WorkerProcess::isAlive)
                .orElse(false);
        }
        return ProcessHandle.of(pid).filter(ProcessHandle::isAlive).isPresent();
    }

    private boolean hasExplicitDirOverride() {
        boolean localOverride = !".".equals(dir.trim());
        boolean parentOverride = nonNull(parentCommand)
            && !".".equals(parentCommand.getDir().trim());
        return localOverride || parentOverride;
    }

    private Path resolveEffectiveRepoRoot() {
        if (hasExplicitDirOverride()) {
            return getWorkspaceRoot();
        }
        return workspaceResolver.resolveRepoRoot();
    }

    private ProjectId resolveEffectiveProjectId(Path repoRoot) {
        if (hasExplicitDirOverride()) {
            return projectResolver.resolveForPath(repoRoot);
        }
        return projectResolver.resolveProjectId();
    }

    private Path resolveEffectiveWorktreeDir(Path repoRoot, String targetTaskId) {
        if (hasExplicitDirOverride()) {
            return WorktreeLayout.forRoot(repoRoot).worktreeDir(TaskId.of(targetTaskId));
        }
        return workspaceResolver.resolveWorktreeDir(targetTaskId);
    }
}
