package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.cognitive.CognitiveTddPipeline;
import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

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
    private final CognitiveTddPipeline cognitivePipeline;
    private final RetrospectiveLearningCoordinator retrospectiveCoordinator;
    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();
    private final SecretRedactionFilter secretFilter = new SecretRedactionFilter();

    @Inject
    public WorktreeTaskExecutor(
        StateSocketService socketService,
        StateSyncService stateSyncService,
        BackendBuildService buildService,
        DesktopAlertService alertService,
        TaskPersistenceService persistenceService,
        GitWorktreeService worktreeService,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator,
        CognitiveTddPipeline cognitivePipeline,
        RetrospectiveLearningCoordinator retrospectiveCoordinator
    ) {
        this.socketService = socketService;
        this.stateSyncService = stateSyncService;
        this.buildService = buildService;
        this.alertService = alertService;
        this.persistenceService = persistenceService;
        this.worktreeService = worktreeService;
        this.remoteDeliveryOrchestrator = remoteDeliveryOrchestrator;
        this.cognitivePipeline = cognitivePipeline;
        this.retrospectiveCoordinator = retrospectiveCoordinator;
    }

    public WorktreeTaskExecutor(
        StateSocketService socketService,
        StateSyncService stateSyncService,
        BackendBuildService buildService,
        DesktopAlertService alertService,
        TaskPersistenceService persistenceService,
        GitWorktreeService worktreeService,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator
    ) {
        this(
            socketService,
            stateSyncService,
            buildService,
            alertService,
            persistenceService,
            worktreeService,
            remoteDeliveryOrchestrator,
            null,
            null
        );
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
            null,
            null,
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
            null,
            null,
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
        boolean autoApprove,
        boolean offline,
        DevAgentConfig config,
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
        DevAgentConfig effectiveConfig = Objects.requireNonNullElseGet(
            request.config(), () -> configLoader.loadForWorkspace(repoRoot)
        );
        String baseCommit = nonNull(request.allocation()) ? request.allocation().baseCommit() : null;
        CognitiveExecutionResult cognitiveResult = null;
        if (nonNull(cognitivePipeline)) {
            WorktreeState codingState = initialState.toBuilder()
                .status(TaskStatus.GREEN_PATCH)
                .phase(TaskStatus.GREEN_PATCH.name())
                .updatedAt(Instant.now())
                .lastMessage("Running cognitive planning and inner TDD loop")
                .build();
            socketService.writeHeartbeat(repoRoot, codingState);
            cognitiveResult = cognitivePipeline.execute(
                CognitiveTddPipeline.PipelineRequest.builder()
                    .repoRoot(repoRoot)
                    .worktreePath(executionRoot)
                    .state(codingState)
                    .instruction(request.instruction())
                    .baseCommit(baseCommit)
                    .targetDir(targetDir.value())
                    .autoApprove(request.autoApprove())
                    .offline(request.offline())
                    .config(effectiveConfig)
                    .build()
            );
            if (nonNull(cognitiveResult) && nonNull(cognitiveResult.approvedPlanJson())) {
                persistTaskRun(codingState, request.allocation(), request.instruction(), cognitiveResult.approvedPlanJson());
            }
            if (nonNull(cognitiveResult) && !cognitiveResult.succeeded()) {
                return codingState.toBuilder()
                    .status(TaskStatus.FAILED)
                    .phase(TaskStatus.FAILED.name())
                    .updatedAt(Instant.now())
                    .lastMessage(Objects.requireNonNullElse(cognitiveResult.summaryMessage(), "Cognitive TDD execution failed"))
                    .build();
            }
        }

        WorktreeState buildOutcome = verifyWorkspaceBuild(repoRoot, executionRoot, initialState, targetDir);
        if (buildOutcome.status() != TaskStatus.COMPLETED) {
            return buildOutcome;
        }

        RemoteDeliveryOutcome deliveryOutcome = null;
        WorktreeState terminalOutcome = buildOutcome;
        if (nonNull(remoteDeliveryOrchestrator) && !request.offline()) {
            deliveryOutcome = remoteDeliveryOrchestrator.deliver(
                RemoteDeliveryOrchestrator.DeliveryRequest.builder()
                    .repoRoot(repoRoot)
                    .worktreePath(executionRoot)
                    .state(buildOutcome)
                    .instruction(request.instruction())
                    .baseCommit(baseCommit)
                    .targetDir(targetDir.value())
                    .offline(request.offline())
                    .config(effectiveConfig)
                    .build()
            );
            if (nonNull(deliveryOutcome) && !deliveryOutcome.skipped()) {
                if (nonNull(request.out()) && nonNull(deliveryOutcome.summaryMessage())) {
                    request.out().println("[dev-agent] " + deliveryOutcome.summaryMessage());
                }
                if (deliveryOutcome.executed() && !deliveryOutcome.deliverySucceeded()) {
                    terminalOutcome = buildOutcome.toBuilder()
                        .status(TaskStatus.FAILED)
                        .phase(TaskStatus.FAILED.name())
                        .updatedAt(Instant.now())
                        .lastMessage(deliveryOutcome.summaryMessage())
                        .build();
                } else {
                    terminalOutcome = buildOutcome.toBuilder()
                        .status(TaskStatus.COMPLETED)
                        .phase(TaskStatus.COMPLETED.name())
                        .updatedAt(Instant.now())
                        .lastMessage(Objects.requireNonNullElse(deliveryOutcome.summaryMessage(), buildOutcome.lastMessage()))
                        .build();
                }
            }
        }

        runRetrospectiveIfConfigured(
            request, repoRoot, executionRoot, terminalOutcome, effectiveConfig, cognitiveResult, deliveryOutcome
        );
        return terminalOutcome;
    }

    private void runRetrospectiveIfConfigured(
        ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState terminalOutcome,
        DevAgentConfig config,
        CognitiveExecutionResult cognitiveResult,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
        if (isNull(retrospectiveCoordinator) || isNull(cognitiveResult)) {
            return;
        }
        String approvedPlan = cognitiveResult.approvedPlanJson();
        TaskRun savedRun = persistTaskRun(terminalOutcome, request.allocation(), request.instruction(), approvedPlan);
        Long taskRunId = nonNull(savedRun) ? savedRun.id() : null;

        if (nonNull(worktreeService) && (isNull(deliveryOutcome) || deliveryOutcome.skipped())) {
            commitPendingLocalChangesSafely(executionRoot, terminalOutcome.taskId());
        }

        String firstCandidateSha = cognitiveResult.firstCandidateSha();
        String initialPrSha = nonNull(deliveryOutcome) && nonNull(deliveryOutcome.initialPrSha())
            ? deliveryOutcome.initialPrSha()
            : firstCandidateSha;
        String finalCommitSha = nonNull(deliveryOutcome) && nonNull(deliveryOutcome.finalCommitSha())
            ? deliveryOutcome.finalCommitSha()
            : resolveCommitSafely(executionRoot, initialPrSha);

        int remoteTurns = nonNull(deliveryOutcome) ? deliveryOutcome.remoteRemediationTurns() : 0;
        Integer prNumber = nonNull(deliveryOutcome) && nonNull(deliveryOutcome.pullRequest())
            ? (int) deliveryOutcome.pullRequest().number()
            : null;

        Set<String> triggers = new LinkedHashSet<>(cognitiveResult.triggerSources());
        if (nonNull(deliveryOutcome)) {
            triggers.addAll(deliveryOutcome.triggerSources());
        }
        List<String> notes = new ArrayList<>(cognitiveResult.remediationNotes());
        if (nonNull(deliveryOutcome) && !deliveryOutcome.skipped() && nonNull(deliveryOutcome.summaryMessage())) {
            notes.add(deliveryOutcome.summaryMessage());
        }

        try {
            retrospectiveCoordinator.recordAndDistill(
                RetrospectiveDistillationService.DistillationRequest.builder()
                    .repoRoot(repoRoot)
                    .worktreePath(executionRoot)
                    .projectId(terminalOutcome.projectId())
                    .taskRunId(taskRunId)
                    .taskId(terminalOutcome.taskId())
                    .prNumber(prNumber)
                    .firstCandidateSha(firstCandidateSha)
                    .initialPrSha(initialPrSha)
                    .finalCommitSha(finalCommitSha)
                    .internalReviewTurns(cognitiveResult.internalReviewTurns())
                    .remoteRemediationTurns(remoteTurns)
                    .triggerSources(List.copyOf(triggers))
                    .remediationNotes(List.copyOf(notes))
                    .config(config.learning())
                    .build()
            );
        } catch (RuntimeException _) {
            // Non-blocking fallback so retrospective I/O errors never mask task completion
        }
    }

    private void commitPendingLocalChangesSafely(Path executionRoot, String taskId) {
        try {
            worktreeService.commitChanges(executionRoot, "feat(" + taskId + "): implement verified changes");
        } catch (RuntimeException _) {
            // Clean tree or non-git temp dir in unit tests
        }
    }

    private String resolveCommitSafely(Path executionRoot, String fallback) {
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
