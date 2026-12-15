package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Coordinates isolated worktree verification, terminal state heartbeat emission, merged H2
 * persistence with Markdown projection, desktop completion notifications, and worktree pruning.
 */
@ApplicationScoped
public class WorktreeTaskExecutor {

    private final StateSocketService socketService;
    private final StateSyncService stateSyncService;
    private final BackendBuildService buildService;
    private final DesktopAlertService alertService;
    private final TaskPersistenceService persistenceService;
    private final GitWorktreeService worktreeService;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public WorktreeTaskExecutor(
        StateSocketService socketService,
        StateSyncService stateSyncService,
        BackendBuildService buildService,
        DesktopAlertService alertService,
        TaskPersistenceService persistenceService,
        GitWorktreeService worktreeService,
        SecretRedactionFilter secretFilter
    ) {
        this.socketService = socketService;
        this.stateSyncService = stateSyncService;
        this.buildService = buildService;
        this.alertService = alertService;
        this.persistenceService = persistenceService;
        this.worktreeService = worktreeService;
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public WorktreeTaskExecutor(
        StateSocketService socketService,
        StateSyncService stateSyncService,
        BackendBuildService buildService,
        DesktopAlertService alertService,
        TaskPersistenceService persistenceService,
        GitWorktreeService worktreeService
    ) {
        this(
            socketService,
            stateSyncService,
            buildService,
            alertService,
            persistenceService,
            worktreeService,
            new SecretRedactionFilter()
        );
    }

    public WorktreeTaskExecutor() {
        this(
            new StateSocketService(),
            new StateSyncService(),
            new BackendBuildService(new WorkspaceContextResolver(), new SubprocessExecutor()),
            new DesktopAlertService(),
            new TaskPersistenceService(),
            new GitWorktreeService(),
            new SecretRedactionFilter()
        );
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record ExecutionRequest(
        Path repoRoot,
        Path executionRoot,
        WorktreeState initialState,
        WorktreeAllocation allocation,
        String baseCommit,
        String instruction,
        TargetDir targetDir,
        boolean autoPruneOnComplete,
        boolean autoApprove,
        boolean offline,
        Predicate<ImplementationPlan> planApprovalHandler,
        DevAgentConfig config,
        PrintWriter out,
        PrintWriter err
    ) {
    }

    public WorktreeState executeInWorktree(ExecutionRequest request) {
        TargetDir effectiveTarget = Objects.requireNonNullElse(request.targetDir(), TargetDir.DEFAULT);
        return executeWithLifecycle(
            request,
            () -> verifyWorkspaceBuild(request.repoRoot(), request.executionRoot(), request.initialState(), effectiveTarget)
        );
    }

    public WorktreeState executeWithLifecycle(ExecutionRequest request, Supplier<WorktreeState> stageRunner) {
        Path repoRoot = request.repoRoot();
        Path executionRoot = request.executionRoot();
        WorktreeState initialState = request.initialState();
        WorktreeAllocation allocation = request.allocation();
        String instruction = request.instruction();
        boolean autoPruneOnComplete = request.autoPruneOnComplete();
        PrintWriter err = request.err();

        WorktreeState terminalState;
        try {
            terminalState = WorktreeExecutionContext.runInWorktree(executionRoot, stageRunner::get);
        } catch (Exception e) {
            String redactedError = secretFilter.sanitize(Objects.toString(e.getMessage(), e.getClass().getSimpleName())).value();
            if (nonNull(err)) {
                err.println("[dev-agent] Worker execution failed for task " + initialState.taskId() + ": " + redactedError);
            }
            terminalState = initialState.toBuilder()
                .status(TaskStatus.FAILED)
                .phase(TaskStatus.FAILED.name())
                .updatedAt(Instant.now())
                .lastMessage("Execution failed: " + redactedError)
                .build();
        }

        socketService.writeHeartbeat(repoRoot, terminalState);
        persistTaskRun(terminalState, allocation, instruction);
        alertService.notifyTaskOutcome(repoRoot, terminalState);

        if (terminalState.status() == TaskStatus.COMPLETED
            && autoPruneOnComplete
            && !repoRoot.equals(executionRoot)) {
            worktreeService.removeWorktree(repoRoot, terminalState.taskId(), false, terminalState.branch());
        }
        return terminalState;
    }

    public void writeHeartbeat(Path repoRoot, WorktreeState state) {
        socketService.writeHeartbeat(repoRoot, state);
    }

    public TaskRun persistTaskRun(WorktreeState state, WorktreeAllocation allocation, String instruction) {
        return persistTaskRun(state, allocation, instruction, null);
    }

    public TaskRun persistTaskRun(
        WorktreeState state,
        WorktreeAllocation allocation,
        String instruction,
        String approvedPlanJson
    ) {
        try {
            Optional<TaskRun> existingOpt = persistenceService.findByProjectAndTask(state.projectId(), state.taskId());
            TaskRun run = existingOpt
                .map(existing -> mergeExistingRun(existing, state, allocation, instruction, approvedPlanJson))
                .orElseGet(() -> createNewRun(state, allocation, instruction, approvedPlanJson));

            TaskRun saved = persistenceService.saveTask(run);
            if (nonNull(saved)) {
                stateSyncService.projectToMarkdown(saved);
            }
            return saved;
        } catch (RuntimeException _) {
            // Non-blocking fallback when persistence runtime is unavailable
            return null;
        }
    }

    public WorktreeState verifyWorkspaceBuild(
        Path repoRoot,
        Path executionRoot,
        WorktreeState runningState,
        TargetDir targetDir
    ) {
        WorktreeState verifying = runningState.toBuilder()
            .status(TaskStatus.VERIFYING)
            .phase(TaskStatus.VERIFYING.name())
            .updatedAt(Instant.now())
            .lastMessage("Verifying workspace build inside worktree")
            .build();
        socketService.writeHeartbeat(repoRoot, verifying);

        if (buildService.hasApplicableBuildSystem(executionRoot)) {
            SanitizedLog log = buildService.compile(executionRoot, null, targetDir.value());
            if (nonNull(log) && (log.exitCode() != 0 || log.hasErrors())) {
                return verifying.toBuilder()
                    .status(TaskStatus.FAILED)
                    .phase(TaskStatus.FAILED.name())
                    .updatedAt(Instant.now())
                    .lastMessage("Build verification failed with exit code " + log.exitCode())
                    .build();
            }
        }

        return verifying.toBuilder()
            .status(TaskStatus.COMPLETED)
            .phase(TaskStatus.COMPLETED.name())
            .updatedAt(Instant.now())
            .lastMessage("Completed in isolated worktree")
            .build();
    }

    public String resolveBaseCommit(String projectId, String taskId, Path executionRoot) {
        if (nonNull(persistenceService) && nonNull(projectId) && nonNull(taskId)) {
            try {
                Optional<String> persisted = persistenceService.findByProjectAndTask(projectId, taskId)
                    .map(TaskRun::baseCommit)
                    .filter(sha -> nonNull(sha) && !sha.isBlank());
                if (persisted.isPresent()) {
                    return persisted.get();
                }
            } catch (RuntimeException _) {
                // Fall back to Git worktree inspection when persistence is unavailable
            }
        }
        if (nonNull(worktreeService) && nonNull(executionRoot) && worktreeService.isGitRepository(executionRoot)) {
            try {
                String head = worktreeService.resolveCurrentCommit(executionRoot);
                if (nonNull(head) && !head.isBlank()) {
                    return head;
                }
            } catch (RuntimeException _) {
                // Ignore if HEAD cannot be resolved
            }
        }
        return null;
    }

    public String resolveEffectiveBaseCommit(ExecutionRequest request, WorktreeState initialState, Path executionRoot) {
        if (nonNull(request.baseCommit()) && !request.baseCommit().isBlank()) {
            return request.baseCommit();
        }
        if (nonNull(request.allocation()) && nonNull(request.allocation().baseCommit()) && !request.allocation().baseCommit().isBlank()) {
            return request.allocation().baseCommit();
        }
        return resolveBaseCommit(initialState.projectId(), initialState.taskId(), executionRoot);
    }

    public void commitPendingLocalChangesSafely(Path executionRoot, String taskId) {
        if (isNull(worktreeService)) {
            return;
        }
        try {
            worktreeService.commitChanges(executionRoot, "feat(" + taskId + "): implement verified changes");
        } catch (RuntimeException _) {
            // Clean tree or non-git temp dir in unit tests
        }
    }

    public String resolveCommitSafely(Path executionRoot, String fallback) {
        if (isNull(worktreeService)) {
            return fallback;
        }
        try {
            return worktreeService.resolveCurrentCommit(executionRoot);
        } catch (RuntimeException _) {
            return fallback;
        }
    }

    private TaskRun mergeExistingRun(
        TaskRun existing,
        WorktreeState state,
        WorktreeAllocation allocation,
        String instruction,
        String approvedPlanJson
    ) {
        String resolvedStory = existing.userStory();
        if (nonNull(instruction) && !instruction.isBlank()) {
            resolvedStory = instruction;
        }
        String resolvedPlan = existing.approvedPlanJson();
        if (nonNull(approvedPlanJson) && !approvedPlanJson.isBlank()) {
            resolvedPlan = approvedPlanJson;
        }
        String baseCommit = existing.baseCommit();
        if (isNull(baseCommit) && nonNull(allocation)) {
            baseCommit = allocation.baseCommit();
        }
        String checkpointStash = existing.checkpointStash();
        if (isNull(checkpointStash) && nonNull(allocation)) {
            checkpointStash = allocation.checkpointStash();
        }
        return existing.toBuilder()
            .status(state.status())
            .currentPhase(state.phase())
            .branch(Objects.requireNonNullElse(state.branch(), existing.branch()))
            .baseCommit(baseCommit)
            .checkpointStash(checkpointStash)
            .pid(state.pid())
            .updatedAt(state.updatedAt())
            .userStory(resolvedStory)
            .approvedPlanJson(resolvedPlan)
            .build();
    }

    private TaskRun createNewRun(
        WorktreeState state,
        WorktreeAllocation allocation,
        String instruction,
        String approvedPlanJson
    ) {
        String branch = state.branch();
        String baseCommit = null;
        String checkpointStash = null;
        if (nonNull(allocation)) {
            branch = Objects.requireNonNullElse(branch, allocation.branch());
            baseCommit = allocation.baseCommit();
            checkpointStash = allocation.checkpointStash();
        }
        return TaskRun.builder()
            .projectId(state.projectId())
            .taskId(state.taskId())
            .status(state.status())
            .currentPhase(state.phase())
            .branch(branch)
            .baseCommit(baseCommit)
            .checkpointStash(checkpointStash)
            .pid(state.pid())
            .createdAt(state.startedAt())
            .updatedAt(state.updatedAt())
            .userStory(instruction)
            .approvedPlanJson(approvedPlanJson)
            .build();
    }
}
