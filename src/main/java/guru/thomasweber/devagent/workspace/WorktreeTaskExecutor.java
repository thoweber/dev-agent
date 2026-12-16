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
import java.io.Writer;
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
        this.socketService = Objects.requireNonNull(socketService, "socketService must not be null");
        this.stateSyncService = Objects.requireNonNull(stateSyncService, "stateSyncService must not be null");
        this.buildService = Objects.requireNonNull(buildService, "buildService must not be null");
        this.alertService = Objects.requireNonNull(alertService, "alertService must not be null");
        this.persistenceService = Objects.requireNonNull(persistenceService, "persistenceService must not be null");
        this.worktreeService = Objects.requireNonNull(worktreeService, "worktreeService must not be null");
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
        public ExecutionRequest {
            allocation = Objects.requireNonNullElseGet(allocation, () -> WorktreeAllocation.builder().build());
            baseCommit = Objects.requireNonNullElse(baseCommit, "");
            instruction = Objects.requireNonNullElse(instruction, "");
            targetDir = Objects.requireNonNullElse(targetDir, TargetDir.DEFAULT);
            out = Objects.requireNonNullElseGet(out, () -> new PrintWriter(Writer.nullWriter()));
            err = Objects.requireNonNullElseGet(err, () -> new PrintWriter(Writer.nullWriter()));
        }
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
            err.println("[dev-agent] Worker execution failed for task " + initialState.taskId() + ": " + redactedError);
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

    public Optional<TaskRun> persistTaskRun(WorktreeState state, WorktreeAllocation allocation, String instruction) {
        return persistTaskRun(state, allocation, instruction, "");
    }

    public Optional<TaskRun> persistTaskRun(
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

            Optional.ofNullable(persistenceService.saveTask(run))
                .ifPresent(stateSyncService::projectToMarkdown);
            return Optional.ofNullable(persistenceService.findByProjectAndTask(state.projectId(), state.taskId())
                .orElse(run));
        } catch (RuntimeException _) {
            // Non-blocking fallback when persistence runtime is unavailable
            return Optional.empty();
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
            SanitizedLog log = Objects.requireNonNullElseGet(
                buildService.compile(executionRoot, "", targetDir.value()),
                () -> SanitizedLog.builder().build()
            );
            if (log.exitCode() != 0 || log.hasErrors()) {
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

    public Optional<String> resolveBaseCommit(String projectId, String taskId, Path executionRoot) {
        Objects.requireNonNull(projectId, "projectId must not be null");
        Objects.requireNonNull(taskId, "taskId must not be null");
        Objects.requireNonNull(executionRoot, "executionRoot must not be null");
        if (!projectId.isBlank() && !taskId.isBlank()) {
            try {
                Optional<String> persisted = persistenceService.findByProjectAndTask(projectId, taskId)
                    .map(TaskRun::baseCommit)
                    .filter(sha -> !sha.isBlank());
                if (persisted.isPresent()) {
                    return persisted;
                }
            } catch (RuntimeException _) {
                // Fall back to Git worktree inspection when persistence is unavailable
            }
        }
        if (worktreeService.isGitRepository(executionRoot)) {
            try {
                Optional<String> head = Optional.ofNullable(worktreeService.resolveCurrentCommit(executionRoot))
                    .filter(sha -> !sha.isBlank());
                if (head.isPresent()) {
                    return head;
                }
            } catch (RuntimeException _) {
                // Ignore if HEAD cannot be resolved
            }
        }
        return Optional.empty();
    }

    public Optional<String> resolveEffectiveBaseCommit(ExecutionRequest request, WorktreeState initialState, Path executionRoot) {
        if (!request.baseCommit().isBlank()) {
            return Optional.of(request.baseCommit());
        }
        if (!request.allocation().baseCommit().isBlank()) {
            return Optional.of(request.allocation().baseCommit());
        }
        return resolveBaseCommit(initialState.projectId(), initialState.taskId(), executionRoot);
    }

    public void commitPendingLocalChangesSafely(Path executionRoot, String taskId) {
        try {
            worktreeService.commitChanges(executionRoot, "feat(" + taskId + "): implement verified changes");
        } catch (RuntimeException _) {
            // Clean tree or non-git temp dir in unit tests
        }
    }

    public String resolveCommitSafely(Path executionRoot, String fallback) {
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
