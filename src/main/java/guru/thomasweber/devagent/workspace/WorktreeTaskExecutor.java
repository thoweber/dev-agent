package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.ChatMessage;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.io.PrintWriter;
import java.io.Writer;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;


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
        this.secretFilter = secretFilter;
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
    @Getter
    @Accessors(fluent = true)
    @EqualsAndHashCode
    @ToString
    @Builder(toBuilder = true)
    public static final class ExecutionRequest {

        private final Path repoRoot;
        private final Path executionRoot;
        private final WorktreeState initialState;
        private final WorktreeAllocation allocation;
        private final @Nullable CommitSha baseCommit;
        private final String instruction;
        private final TargetDir targetDir;
        private final boolean autoPruneOnComplete;
        private final boolean autoApprove;
        private final boolean offline;
        private final Predicate<ImplementationPlan> planApprovalHandler;
        private final @Nullable DevAgentConfig config;
        private final PrintWriter out;
        private final PrintWriter err;

        @SuppressWarnings({"java:S107", "java:S1144"})
        private ExecutionRequest(
            Path repoRoot,
            Path executionRoot,
            WorktreeState initialState,
            WorktreeAllocation allocation,
            @Nullable CommitSha baseCommit,
            String instruction,
            TargetDir targetDir,
            boolean autoPruneOnComplete,
            boolean autoApprove,
            boolean offline,
            Predicate<ImplementationPlan> planApprovalHandler,
            @Nullable DevAgentConfig config,
            PrintWriter out,
            PrintWriter err
        ) {
            this.repoRoot = repoRoot;
            this.executionRoot = executionRoot;
            this.initialState = initialState;
            this.allocation = Objects.requireNonNullElseGet(
                allocation,
                () -> WorktreeAllocation.builder()
                    .taskId(initialState.taskId())
                    .branch(initialState.branch())
                    .build()
            );
            this.baseCommit = baseCommit;
            this.instruction = instruction;
            this.targetDir = targetDir;
            this.autoPruneOnComplete = autoPruneOnComplete;
            this.autoApprove = autoApprove;
            this.offline = offline;
            this.planApprovalHandler = planApprovalHandler;
            this.config = config;
            this.out = out;
            this.err = err;
        }

        public static ExecutionRequestBuilder builder() {
            return new ExecutionRequestBuilder()
                .instruction("")
                .targetDir(TargetDir.DEFAULT)
                .out(new PrintWriter(Writer.nullWriter()))
                .err(new PrintWriter(Writer.nullWriter()));
        }

        public Optional<CommitSha> baseCommit() {
            return Optional.ofNullable(baseCommit);
        }

        public Optional<DevAgentConfig> config() {
            return Optional.ofNullable(config);
        }
    }

    public WorktreeState executeInWorktree(ExecutionRequest request) {
        return executeWithLifecycle(
            request,
            () -> verifyWorkspaceBuild(request.repoRoot(), request.executionRoot(), request.initialState(), request.targetDir())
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
        } catch (SecurityException ex) {
            String redactedError = secretFilter.sanitize(Objects.toString(ex.getMessage(), ex.getClass().getSimpleName())).value();
            WorktreeState failedState = initialState.toBuilder()
                .status(TaskStatus.FAILED)
                .updatedAt(Instant.now())
                .lastMessage(ChatMessage.of("Security violation: " + redactedError))
                .build();
            recordSecurityFailureSafely(repoRoot, failedState, allocation, instruction, ex);
            throw ex;
        } catch (Exception e) {
            String redactedError = secretFilter.sanitize(Objects.toString(e.getMessage(), e.getClass().getSimpleName())).value();
            err.println("[dev-agent] Worker execution failed for task " + initialState.taskId() + ": " + redactedError);
            terminalState = initialState.toBuilder()
                .status(TaskStatus.FAILED)
                .updatedAt(Instant.now())
                .lastMessage(ChatMessage.of("Execution failed: " + redactedError))
                .build();
        }

        socketService.writeHeartbeat(repoRoot, terminalState);
        persistTaskRun(terminalState, allocation, instruction);
        alertService.notifyTaskOutcome(repoRoot, terminalState);

        if (terminalState.status() == TaskStatus.COMPLETED
            && autoPruneOnComplete
            && !repoRoot.equals(executionRoot)) {
            worktreeService.removeWorktree(repoRoot, terminalState.taskId(), false, terminalState.branch().value());
        }
        return terminalState;
    }

    private void recordSecurityFailureSafely(
        Path repoRoot,
        WorktreeState failedState,
        WorktreeAllocation allocation,
        String instruction,
        SecurityException primary
    ) {
        try {
            socketService.writeHeartbeat(repoRoot, failedState);
        } catch (RuntimeException bookkeepingFailure) {
            primary.addSuppressed(bookkeepingFailure);
        }
        try {
            persistTaskRun(failedState, allocation, instruction);
        } catch (RuntimeException bookkeepingFailure) {
            primary.addSuppressed(bookkeepingFailure);
        }
        try {
            alertService.notifyTaskOutcome(repoRoot, failedState);
        } catch (RuntimeException bookkeepingFailure) {
            primary.addSuppressed(bookkeepingFailure);
        }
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
            Optional<TaskRun> existingOpt = persistenceService.findByProjectAndTask(
                state.projectId(),
                state.taskId()
            );
            TaskRun run = existingOpt
                .map(existing -> mergeExistingRun(existing, state, allocation, instruction, approvedPlanJson))
                .orElseGet(() -> createNewRun(state, allocation, instruction, approvedPlanJson));

            TaskRun saved = persistenceService.saveTask(run);
            stateSyncService.projectToMarkdown(saved);
            return Optional.of(persistenceService.findByProjectAndTask(
                state.projectId(),
                state.taskId()
            ).orElse(saved));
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
            .updatedAt(Instant.now())
            .lastMessage(ChatMessage.of("Verifying workspace build inside worktree"))
            .build();
        socketService.writeHeartbeat(repoRoot, verifying);

        if (buildService.hasApplicableBuildSystem(executionRoot)) {
            SanitizedLog log = buildService.compile(executionRoot, "", targetDir);
            if (log.exitCode() != 0 || log.hasErrors()) {
                return verifying.toBuilder()
                    .status(TaskStatus.FAILED)
                    .updatedAt(Instant.now())
                    .lastMessage(ChatMessage.of("Build verification failed with exit code " + log.exitCode()))
                    .build();
            }
        }

        return verifying.toBuilder()
            .status(TaskStatus.COMPLETED)
            .updatedAt(Instant.now())
            .lastMessage(ChatMessage.of("Completed in isolated worktree"))
            .build();
    }

    public Optional<CommitSha> resolveBaseCommit(ProjectId projectId, TaskId taskId, Path executionRoot) {
        try {
            Optional<CommitSha> persisted = persistenceService.findByProjectAndTask(projectId, taskId)
                .flatMap(TaskRun::baseCommit);
            if (persisted.isPresent()) {
                return persisted;
            }
        } catch (RuntimeException _) {
            // Fall back to Git worktree inspection when persistence is unavailable
        }
        if (worktreeService.isGitRepository(executionRoot)) {
            try {
                String head = worktreeService.resolveCurrentCommit(executionRoot);
                if (!head.isBlank()) {
                    return Optional.of(CommitSha.of(head));
                }
            } catch (RuntimeException _) {
                // Ignore if HEAD cannot be resolved
            }
        }
        return Optional.empty();
    }

    public Optional<CommitSha> resolveEffectiveBaseCommit(ExecutionRequest request, WorktreeState initialState, Path executionRoot) {
        if (request.baseCommit().isPresent()) {
            return request.baseCommit();
        }
        if (request.allocation().baseCommit().isPresent()) {
            return request.allocation().baseCommit();
        }
        return resolveBaseCommit(initialState.projectId(), initialState.taskId(), executionRoot);
    }

    public void commitPendingLocalChangesSafely(Path executionRoot, TaskId taskId) {
        try {
            worktreeService.commitChanges(executionRoot, "feat(" + taskId.value() + "): implement verified changes");
        } catch (RuntimeException _) {
            // Clean tree or non-git temp dir in unit tests
        }
    }

    /**
     * Rolls back the worktree to {@code baseCommit}, rethrowing {@link SecurityException}
     * and returning {@code true} only when {@code git reset} succeeded.
     */
    public boolean rollbackToBaseSafely(Path executionRoot, CommitSha baseCommit, TargetDir targetDir) {
        try {
            worktreeService.resetToBase(executionRoot, baseCommit.value(), targetDir.value());
            return true;
        } catch (SecurityException ex) {
            throw ex;
        } catch (RuntimeException _) {
            return false;
        }
    }

    public String resolveCommitSafely(Path executionRoot, String fallback) {
        try {
            return Objects.requireNonNullElse(worktreeService.resolveCurrentCommit(executionRoot), fallback);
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
        if (!instruction.isBlank()) {
            resolvedStory = instruction;
        }
        String resolvedPlan = existing.approvedPlanJson();
        if (!approvedPlanJson.isBlank()) {
            resolvedPlan = approvedPlanJson;
        }
        Optional<CommitSha> baseCommit = existing.baseCommit();
        if (baseCommit.isEmpty()) {
            baseCommit = allocation.baseCommit();
        }
        String checkpointStash = existing.checkpointStash();
        if (checkpointStash.isBlank() && !allocation.checkpointStash().isBlank()) {
            checkpointStash = allocation.checkpointStash();
        }
        return existing.toBuilder()
            .status(state.status())
            .currentPhase(state.status().name())
            .branch(state.branch())
            .baseCommit(baseCommit.orElse(null))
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
        String checkpointStash = allocation.checkpointStash();
        return TaskRun.builder()
            .projectId(state.projectId())
            .taskId(state.taskId())
            .status(state.status())
            .currentPhase(state.status().name())
            .branch(state.branch())
            .checkpointStash(checkpointStash)
            .pid(state.pid())
            .createdAt(state.startedAt())
            .updatedAt(state.updatedAt())
            .userStory(instruction)
            .approvedPlanJson(approvedPlanJson)
            .build();
    }
}
