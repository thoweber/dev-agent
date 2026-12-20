package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.cognitive.CognitiveContextLoader;
import guru.thomasweber.devagent.cognitive.CognitiveTddPipeline;
import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.BudgetExceededException;
import guru.thomasweber.devagent.model.ChatMessage;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.remote.RemoteDeliveryOrchestrator;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.workspace.WorktreeTaskExecutor;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Application-layer coordinator orchestrating cognitive TDD synthesis, isolated build verification,
 * remote PR delivery, and retrospective learning atop {@link WorktreeTaskExecutor} (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class FeatureLifecycleCoordinator {

    private static final Logger LOG = Logger.getLogger(FeatureLifecycleCoordinator.class);
    private static final String CLI_PREFIX = "[dev-agent] ";

    private final WorktreeTaskExecutor worktreeTaskExecutor;
    private final CognitiveContextLoader contextLoader;
    private final @Nullable CognitiveTddPipeline cognitivePipeline;
    private final @Nullable RemoteDeliveryOrchestrator remoteDeliveryOrchestrator;
    private final @Nullable RetrospectiveLearningCoordinator retrospectiveCoordinator;
    private final @Nullable TaskBudgetTracker budgetTracker;
    private final DevAgentConfigLoader configLoader;

    @Inject
    public FeatureLifecycleCoordinator(
        WorktreeTaskExecutor worktreeTaskExecutor,
        CognitiveContextLoader contextLoader,
        CognitiveTddPipeline cognitivePipeline,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator,
        RetrospectiveLearningCoordinator retrospectiveCoordinator,
        TaskBudgetTracker budgetTracker,
        DevAgentConfigLoader configLoader
    ) {
        this.worktreeTaskExecutor = worktreeTaskExecutor;
        this.contextLoader = contextLoader;
        this.cognitivePipeline = cognitivePipeline;
        this.remoteDeliveryOrchestrator = remoteDeliveryOrchestrator;
        this.retrospectiveCoordinator = retrospectiveCoordinator;
        this.budgetTracker = budgetTracker;
        this.configLoader = configLoader;
    }

    public FeatureLifecycleCoordinator(
        WorktreeTaskExecutor worktreeTaskExecutor,
        CognitiveContextLoader contextLoader,
        CognitiveTddPipeline cognitivePipeline,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator,
        RetrospectiveLearningCoordinator retrospectiveCoordinator,
        DevAgentConfigLoader configLoader
    ) {
        this.worktreeTaskExecutor = worktreeTaskExecutor;
        this.contextLoader = contextLoader;
        this.cognitivePipeline = cognitivePipeline;
        this.remoteDeliveryOrchestrator = remoteDeliveryOrchestrator;
        this.retrospectiveCoordinator = retrospectiveCoordinator;
        this.budgetTracker = null;
        this.configLoader = configLoader;
    }

    public FeatureLifecycleCoordinator(
        WorktreeTaskExecutor worktreeTaskExecutor,
        CognitiveTddPipeline cognitivePipeline,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator,
        RetrospectiveLearningCoordinator retrospectiveCoordinator,
        DevAgentConfigLoader configLoader
    ) {
        this.worktreeTaskExecutor = worktreeTaskExecutor;
        this.contextLoader = new CognitiveContextLoader();
        this.cognitivePipeline = cognitivePipeline;
        this.remoteDeliveryOrchestrator = remoteDeliveryOrchestrator;
        this.retrospectiveCoordinator = retrospectiveCoordinator;
        this.budgetTracker = null;
        this.configLoader = configLoader;
    }

    public FeatureLifecycleCoordinator(
        WorktreeTaskExecutor worktreeTaskExecutor,
        CognitiveTddPipeline cognitivePipeline,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator,
        RetrospectiveLearningCoordinator retrospectiveCoordinator,
        TaskBudgetTracker budgetTracker,
        DevAgentConfigLoader configLoader
    ) {
        this(
            worktreeTaskExecutor,
            new CognitiveContextLoader(),
            cognitivePipeline,
            remoteDeliveryOrchestrator,
            retrospectiveCoordinator,
            budgetTracker,
            configLoader
        );
    }

    public FeatureLifecycleCoordinator(WorktreeTaskExecutor worktreeTaskExecutor) {
        this.worktreeTaskExecutor = worktreeTaskExecutor;
        this.contextLoader = new CognitiveContextLoader();
        this.cognitivePipeline = null;
        this.remoteDeliveryOrchestrator = null;
        this.retrospectiveCoordinator = null;
        this.budgetTracker = null;
        this.configLoader = new DevAgentConfigLoader();
    }

    public WorktreeState execute(WorktreeTaskExecutor.ExecutionRequest request) {
        if (isNull(cognitivePipeline) && isNull(remoteDeliveryOrchestrator) && isNull(retrospectiveCoordinator)) {
            return worktreeTaskExecutor.executeInWorktree(request);
        }
        return worktreeTaskExecutor.executeWithLifecycle(request, () -> runStages(request));
    }

    public Optional<TaskRun> persistTaskRun(
        WorktreeState state,
        WorktreeAllocation allocation,
        String instruction
    ) {
        return worktreeTaskExecutor.persistTaskRun(state, allocation, instruction);
    }

    public Optional<CommitSha> resolveBaseCommit(ProjectId projectId, TaskId taskId, Path executionRoot) {
        return worktreeTaskExecutor.resolveBaseCommit(projectId, taskId, executionRoot);
    }

    private WorktreeState runStages(WorktreeTaskExecutor.ExecutionRequest request) {
        Path repoRoot = request.repoRoot();
        Path executionRoot = request.executionRoot();
        WorktreeState initialState = request.initialState();
        TargetDir targetDir = request.targetDir();
        DevAgentConfig effectiveConfig = request.config().orElseGet(() -> configLoader.loadForWorkspace(repoRoot));
        CommitSha baseCommit = worktreeTaskExecutor.resolveEffectiveBaseCommit(request, initialState, executionRoot)
            .orElse(null);

        try {
            if (nonNull(budgetTracker)) {
                return budgetTracker.runWithinBudget(
                    initialState.taskId(),
                    effectiveConfig.budget(),
                    initialState.modelCost(),
                    () -> {
                        WorktreeState outcome = executeBudgetedStages(
                            request, repoRoot, executionRoot, initialState, targetDir, baseCommit, effectiveConfig
                        );
                        return applyConsumedCost(outcome, budgetTracker);
                    }
                );
            }
            return executeBudgetedStages(request, repoRoot, executionRoot, initialState, targetDir, baseCommit, effectiveConfig);
        } catch (BudgetExceededException ex) {
            return handleBudgetExceeded(request, executionRoot, initialState, targetDir, baseCommit, effectiveConfig, ex);
        }
    }

    private WorktreeState handleBudgetExceeded(
        WorktreeTaskExecutor.ExecutionRequest request,
        Path executionRoot,
        WorktreeState initialState,
        TargetDir targetDir,
        @Nullable CommitSha baseCommit,
        DevAgentConfig effectiveConfig,
        BudgetExceededException ex
    ) {
        boolean shouldRollback = "rollback".equalsIgnoreCase(effectiveConfig.budget().onLimitExceeded());
        String suffix;
        if (!shouldRollback) {
            suffix = " (worktree changes retained)";
        } else if (isNull(baseCommit)) {
            suffix = " (rollback skipped: missing base commit)";
        } else if (!isHeadAtBase(executionRoot, baseCommit)) {
            suffix = " (rollback skipped: HEAD unresolved or ahead of base commit)";
        } else if (worktreeTaskExecutor.rollbackToBaseSafely(executionRoot, baseCommit, targetDir)) {
            suffix = " (worktree rolled back to base commit)";
        } else {
            suffix = " (rollback failed)";
        }
        String summary = ex.getMessage() + suffix;
        request.out().println(CLI_PREFIX + summary);
        return initialState.toBuilder()
            .status(TaskStatus.FAILED)
            .modelCost(ex.snapshot().consumed())
            .updatedAt(Instant.now())
            .lastMessage(ChatMessage.of(summary))
            .build();
    }

    private boolean isHeadAtBase(Path executionRoot, CommitSha baseCommit) {
        String currentHead = worktreeTaskExecutor.resolveCommitSafely(executionRoot, "");
        return !currentHead.isBlank() && currentHead.equals(baseCommit.value());
    }

    private static WorktreeState applyConsumedCost(WorktreeState outcome, TaskBudgetTracker tracker) {
        return tracker.currentSnapshot()
            .map(snapshot -> outcome.toBuilder().modelCost(snapshot.consumed()).build())
            .orElse(outcome);
    }

    private WorktreeState executeBudgetedStages(
        WorktreeTaskExecutor.ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState initialState,
        TargetDir targetDir,
        @Nullable CommitSha baseCommit,
        DevAgentConfig effectiveConfig
    ) {
        Optional<CognitiveExecutionResult> cognitiveResultOpt = executeCognitiveStage(
            request, repoRoot, executionRoot, initialState, targetDir, baseCommit, effectiveConfig
        );
        if (cognitiveResultOpt.isPresent() && !cognitiveResultOpt.get().succeeded()) {
            String failureSummary = cognitiveResultOpt.get().summaryMessage();
            if (failureSummary.isBlank()) {
                failureSummary = "Cognitive TDD execution failed";
            }
            return initialState.toBuilder()
                .status(TaskStatus.FAILED)
                .updatedAt(Instant.now())
                .lastMessage(ChatMessage.of(failureSummary))
                .build();
        }

        WorktreeState buildOutcome = worktreeTaskExecutor.verifyWorkspaceBuild(
            repoRoot, executionRoot, initialState, targetDir
        );
        if (buildOutcome.status() != TaskStatus.COMPLETED) {
            return buildOutcome;
        }

        Optional<RemoteDeliveryOutcome> deliveryOutcomeOpt = executeRemoteDeliveryIfOnline(
            request, repoRoot, executionRoot, buildOutcome, baseCommit, targetDir, effectiveConfig
        );
        WorktreeState terminalOutcome = deliveryOutcomeOpt
            .map(deliveryOutcome -> applyRemoteDeliveryOutcome(request, buildOutcome, deliveryOutcome))
            .orElse(buildOutcome);

        if (cognitiveResultOpt.isPresent() && nonNull(retrospectiveCoordinator)) {
            RemoteDeliveryOutcome effectiveDelivery = deliveryOutcomeOpt.orElseGet(
                () -> RemoteDeliveryOutcome.builder().skipped(true).build()
            );
            try {
                runRetrospectiveIfConfigured(
                    retrospectiveCoordinator,
                    request,
                    terminalOutcome,
                    effectiveConfig,
                    cognitiveResultOpt.get(),
                    effectiveDelivery
                );
            } catch (BudgetExceededException ex) {
                if (effectiveDelivery.executed() && !effectiveDelivery.skipped()) {
                    String warning = ex.getMessage() + " (pushed PR outcome preserved; retrospective halted)";
                    request.out().println(CLI_PREFIX + warning);
                    return terminalOutcome.toBuilder()
                        .modelCost(ex.snapshot().consumed())
                        .updatedAt(Instant.now())
                        .lastMessage(ChatMessage.of(warning))
                        .build();
                }
                throw ex;
            }
        }
        return terminalOutcome;
    }

    private Optional<CognitiveExecutionResult> executeCognitiveStage(
        WorktreeTaskExecutor.ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState initialState,
        TargetDir targetDir,
        @Nullable CommitSha baseCommit,
        DevAgentConfig effectiveConfig
    ) {
        if (isNull(cognitivePipeline)) {
            return Optional.empty();
        }
        WorktreeState codingState = initialState.toBuilder()
            .status(TaskStatus.GREEN_PATCH)
            .updatedAt(Instant.now())
            .lastMessage(ChatMessage.of("Running cognitive planning and inner TDD loop"))
            .build();
        worktreeTaskExecutor.writeHeartbeat(repoRoot, codingState);
        CognitiveContext context = contextLoader.load(repoRoot, executionRoot, request.instruction(), effectiveConfig);
        CognitiveExecutionResult result = cognitivePipeline.execute(
            CognitiveTddPipeline.PipelineRequest.builder()
                .repoRoot(repoRoot)
                .worktreePath(executionRoot)
                .taskId(codingState.taskId())
                .instruction(request.instruction())
                .context(context)
                .baseCommit(baseCommit)
                .targetDir(targetDir)
                .autoApprove(request.autoApprove())
                .offline(request.offline())
                .planApprovalHandler(request.planApprovalHandler())
                .config(effectiveConfig)
                .build()
        );
        if (!result.approvedPlanJson().isBlank()) {
            worktreeTaskExecutor.persistTaskRun(
                codingState, request.allocation(), request.instruction(), result.approvedPlanJson()
            );
        }
        return Optional.of(result);
    }

    private Optional<RemoteDeliveryOutcome> executeRemoteDeliveryIfOnline(
        WorktreeTaskExecutor.ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState buildOutcome,
        @Nullable CommitSha baseCommit,
        TargetDir targetDir,
        DevAgentConfig effectiveConfig
    ) {
        if (isNull(remoteDeliveryOrchestrator) || request.offline()) {
            return Optional.empty();
        }
        return Optional.of(remoteDeliveryOrchestrator.deliver(
            RemoteDeliveryOrchestrator.DeliveryRequest.builder()
                .repoRoot(repoRoot)
                .worktreePath(executionRoot)
                .state(buildOutcome)
                .instruction(request.instruction())
                .baseCommit(baseCommit)
                .targetDir(targetDir)
                .offline(request.offline())
                .config(effectiveConfig)
                .build()
        ));
    }

    private static WorktreeState applyRemoteDeliveryOutcome(
        WorktreeTaskExecutor.ExecutionRequest request,
        WorktreeState buildOutcome,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
        if (deliveryOutcome.skipped()) {
            return buildOutcome;
        }
        if (!deliveryOutcome.summaryMessage().isBlank()) {
            request.out().println("[dev-agent] " + deliveryOutcome.summaryMessage());
        }
        if (deliveryOutcome.executed() && !deliveryOutcome.deliverySucceeded()) {
            return buildOutcome.toBuilder()
                .status(TaskStatus.FAILED)
                .updatedAt(Instant.now())
                .lastMessage(ChatMessage.of(deliveryOutcome.summaryMessage()))
                .build();
        }
        ChatMessage lastMessage = buildOutcome.lastMessage();
        if (!deliveryOutcome.summaryMessage().isBlank()) {
            lastMessage = ChatMessage.of(deliveryOutcome.summaryMessage());
        }
        return buildOutcome.toBuilder()
            .status(TaskStatus.COMPLETED)
            .updatedAt(Instant.now())
            .lastMessage(lastMessage)
            .build();
    }

    private void runRetrospectiveIfConfigured(
        RetrospectiveLearningCoordinator coordinator,
        WorktreeTaskExecutor.ExecutionRequest request,
        WorktreeState terminalOutcome,
        DevAgentConfig config,
        CognitiveExecutionResult cognitiveResult,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
        Path repoRoot = request.repoRoot();
        Path executionRoot = request.executionRoot();
        Optional<TaskRun> savedRunOpt = worktreeTaskExecutor.persistTaskRun(
            terminalOutcome, request.allocation(), request.instruction(), cognitiveResult.approvedPlanJson()
        );
        long taskRunId = savedRunOpt.map(TaskRun::id).orElse(0L);
        if (deliveryOutcome.skipped()) {
            worktreeTaskExecutor.commitPendingLocalChangesSafely(executionRoot, terminalOutcome.taskId());
        }
        CommitSha firstCandidateSha = cognitiveResult.firstCandidateSha().orElse(null);
        CommitSha initialPrSha = deliveryOutcome.initialPrSha().orElse(firstCandidateSha);
        CommitSha finalCommitSha = resolveFinalCommitSha(executionRoot, initialPrSha, deliveryOutcome);
        List<String> triggers = collectTriggers(cognitiveResult, deliveryOutcome);
        List<String> notes = collectNotes(cognitiveResult, deliveryOutcome);

        try {
            coordinator.recordAndDistill(
                RetrospectiveDistillationService.DistillationRequest.builder()
                    .repoRoot(repoRoot)
                    .worktreePath(executionRoot)
                    .projectId(terminalOutcome.projectId())
                    .taskRunId(taskRunId)
                    .taskId(terminalOutcome.taskId())
                    .prNumber(extractPrNumber(deliveryOutcome).orElse(0))
                    .firstCandidateSha(firstCandidateSha)
                    .initialPrSha(initialPrSha)
                    .finalCommitSha(finalCommitSha)
                    .internalReviewTurns(cognitiveResult.internalReviewTurns())
                    .remoteRemediationTurns(extractRemoteTurns(deliveryOutcome))
                    .triggerSources(triggers)
                    .remediationNotes(notes)
                    .config(config.learning())
                    .build()
            );
        } catch (BudgetExceededException ex) {
            throw ex;
        } catch (RuntimeException e) {
            LOG.warnf("Retrospective learning skipped for task %s (%s)", terminalOutcome.taskId(), e.getClass().getSimpleName());
            // Non-blocking fallback so retrospective I/O errors never mask task completion
        }
    }

    private @Nullable CommitSha resolveFinalCommitSha(
        Path executionRoot,
        @Nullable CommitSha fallbackSha,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
        if (deliveryOutcome.finalCommitSha().isPresent()) {
            return deliveryOutcome.finalCommitSha().get();
        }
        String fallback = "";
        if (nonNull(fallbackSha)) {
            fallback = fallbackSha.value();
        }
        String resolved = worktreeTaskExecutor.resolveCommitSafely(executionRoot, fallback);
        if (resolved.isBlank()) {
            return null;
        }
        return CommitSha.of(resolved);
    }

    private static Optional<Integer> extractPrNumber(RemoteDeliveryOutcome deliveryOutcome) {
        if (deliveryOutcome.pullRequest().number() > 0) {
            return Optional.of((int) deliveryOutcome.pullRequest().number());
        }
        return Optional.empty();
    }

    private static int extractRemoteTurns(RemoteDeliveryOutcome deliveryOutcome) {
        return deliveryOutcome.remoteRemediationTurns();
    }

    private static List<String> collectTriggers(
        CognitiveExecutionResult cognitiveResult,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
        Set<String> triggers = new LinkedHashSet<>(cognitiveResult.triggerSources());
        triggers.addAll(deliveryOutcome.triggerSources());
        return List.copyOf(triggers);
    }

    private static List<String> collectNotes(
        CognitiveExecutionResult cognitiveResult,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
        List<String> notes = new ArrayList<>(cognitiveResult.remediationNotes());
        if (!deliveryOutcome.skipped() && !deliveryOutcome.summaryMessage().isBlank()) {
            notes.add(deliveryOutcome.summaryMessage());
        }
        return List.copyOf(notes);
    }
}
