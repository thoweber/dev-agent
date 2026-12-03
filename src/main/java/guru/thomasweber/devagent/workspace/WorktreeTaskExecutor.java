package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.remote.RemoteDeliveryOrchestrator;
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
    private final RemoteDeliveryOrchestrator remoteDeliveryOrchestrator;
    private final SecretRedactionFilter secretFilter = new SecretRedactionFilter();

    @Inject
    public WorktreeTaskExecutor(
        StateSocketService socketService,
        StateSyncService stateSyncService,
        BackendBuildService buildService,
        DesktopAlertService alertService,
        TaskPersistenceService persistenceService,
        GitWorktreeService worktreeService,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator
    ) {
        this.socketService = socketService;
        this.stateSyncService = stateSyncService;
        this.buildService = buildService;
        this.alertService = alertService;
        this.persistenceService = persistenceService;
        this.worktreeService = worktreeService;
        this.remoteDeliveryOrchestrator = remoteDeliveryOrchestrator;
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
            null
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
            null
        );
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record ExecutionRequest(
        Path repoRoot,
        Path executionRoot,
        WorktreeState initialState,
        WorktreeAllocation allocation,
        String instruction,
        TargetDir targetDir,
        boolean autoPruneOnComplete,
        boolean offline,
        PrintWriter out,
        PrintWriter err
    ) {
    }

    public WorktreeState executeInWorktree(ExecutionRequest request) {
        Path repoRoot = request.repoRoot();
        Path executionRoot = request.executionRoot();
        WorktreeState initialState = request.initialState();
        WorktreeAllocation allocation = request.allocation();
        String instruction = request.instruction();
        TargetDir effectiveTarget = Objects.requireNonNullElse(request.targetDir(), TargetDir.DEFAULT);
        boolean autoPruneOnComplete = request.autoPruneOnComplete();
        PrintWriter err = request.err();
        WorktreeState terminalState;
        try {
            terminalState = WorktreeExecutionContext.runInWorktree(
                executionRoot,
                () -> executeAndDeliver(request, repoRoot, executionRoot, initialState, effectiveTarget)
            );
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

    public void persistTaskRun(WorktreeState state, WorktreeAllocation allocation, String instruction) {
        try {
            Optional<TaskRun> existingOpt = persistenceService.findByProjectAndTask(state.projectId(), state.taskId());
            TaskRun run = existingOpt
                .map(existing -> mergeExistingRun(existing, state, allocation, instruction))
                .orElseGet(() -> createNewRun(state, allocation, instruction));

            TaskRun saved = persistenceService.saveTask(run);
            if (nonNull(saved)) {
                stateSyncService.projectToMarkdown(saved);
            }
        } catch (RuntimeException _) {
            // Non-blocking fallback when persistence runtime is unavailable
        }
    }

    private WorktreeState verifyWorkspaceBuild(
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

    private WorktreeState executeAndDeliver(
        ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState initialState,
        TargetDir targetDir
    ) {
        WorktreeState buildOutcome = verifyWorkspaceBuild(repoRoot, executionRoot, initialState, targetDir);
        if (buildOutcome.status() != TaskStatus.COMPLETED || isNull(remoteDeliveryOrchestrator) || request.offline()) {
            return buildOutcome;
        }
        String baseCommit = null;
        if (nonNull(request.allocation())) {
            baseCommit = request.allocation().baseCommit();
        }
        RemoteDeliveryOutcome deliveryOutcome = remoteDeliveryOrchestrator.deliver(
            RemoteDeliveryOrchestrator.DeliveryRequest.builder()
                .repoRoot(repoRoot)
                .worktreePath(executionRoot)
                .state(buildOutcome)
                .instruction(request.instruction())
                .baseCommit(baseCommit)
                .targetDir(targetDir.value())
                .offline(request.offline())
                .build()
        );
        if (isNull(deliveryOutcome) || deliveryOutcome.skipped()) {
            return buildOutcome;
        }
        if (nonNull(request.out()) && nonNull(deliveryOutcome.summaryMessage())) {
            request.out().println("[dev-agent] " + deliveryOutcome.summaryMessage());
        }
        if (deliveryOutcome.executed() && !deliveryOutcome.deliverySucceeded()) {
            return buildOutcome.toBuilder()
                .status(TaskStatus.FAILED)
                .phase(TaskStatus.FAILED.name())
                .updatedAt(Instant.now())
                .lastMessage(deliveryOutcome.summaryMessage())
                .build();
        }
        return buildOutcome.toBuilder()
            .status(TaskStatus.COMPLETED)
            .phase(TaskStatus.COMPLETED.name())
            .updatedAt(Instant.now())
            .lastMessage(Objects.requireNonNullElse(deliveryOutcome.summaryMessage(), buildOutcome.lastMessage()))
            .build();
    }

    private TaskRun mergeExistingRun(
        TaskRun existing,
        WorktreeState state,
        WorktreeAllocation allocation,
        String instruction
    ) {
        String resolvedStory = existing.userStory();
        if (nonNull(instruction) && !instruction.isBlank()) {
            resolvedStory = instruction;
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
            .build();
    }

    private TaskRun createNewRun(WorktreeState state, WorktreeAllocation allocation, String instruction) {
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
            .build();
    }
}
