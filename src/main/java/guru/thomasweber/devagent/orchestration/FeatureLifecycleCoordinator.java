package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.cognitive.CognitiveContextLoader;
import guru.thomasweber.devagent.cognitive.CognitiveTddPipeline;
import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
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

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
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

    private final WorktreeTaskExecutor worktreeTaskExecutor;
    private final CognitiveContextLoader contextLoader;
    private final CognitiveTddPipeline cognitivePipeline;
    private final RemoteDeliveryOrchestrator remoteDeliveryOrchestrator;
    private final RetrospectiveLearningCoordinator retrospectiveCoordinator;
    private final DevAgentConfigLoader configLoader;

    @Inject
    public FeatureLifecycleCoordinator(
        WorktreeTaskExecutor worktreeTaskExecutor,
        CognitiveContextLoader contextLoader,
        CognitiveTddPipeline cognitivePipeline,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator,
        RetrospectiveLearningCoordinator retrospectiveCoordinator,
        DevAgentConfigLoader configLoader
    ) {
        this.worktreeTaskExecutor = Objects.requireNonNull(worktreeTaskExecutor, "worktreeTaskExecutor must not be null");
        this.contextLoader = Objects.requireNonNullElseGet(contextLoader, CognitiveContextLoader::new);
        this.cognitivePipeline = cognitivePipeline;
        this.remoteDeliveryOrchestrator = remoteDeliveryOrchestrator;
        this.retrospectiveCoordinator = retrospectiveCoordinator;
        this.configLoader = Objects.requireNonNullElseGet(configLoader, DevAgentConfigLoader::new);
    }

    public FeatureLifecycleCoordinator(
        WorktreeTaskExecutor worktreeTaskExecutor,
        CognitiveTddPipeline cognitivePipeline,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator,
        RetrospectiveLearningCoordinator retrospectiveCoordinator,
        DevAgentConfigLoader configLoader
    ) {
        this(
            worktreeTaskExecutor,
            new CognitiveContextLoader(),
            cognitivePipeline,
            remoteDeliveryOrchestrator,
            retrospectiveCoordinator,
            configLoader
        );
    }

    public FeatureLifecycleCoordinator(WorktreeTaskExecutor worktreeTaskExecutor) {
        this(worktreeTaskExecutor, new CognitiveContextLoader(), null, null, null, new DevAgentConfigLoader());
    }

    public WorktreeState execute(WorktreeTaskExecutor.ExecutionRequest request) {
        if (isNull(cognitivePipeline) && isNull(remoteDeliveryOrchestrator) && isNull(retrospectiveCoordinator)) {
            return worktreeTaskExecutor.executeInWorktree(request);
        }
        return worktreeTaskExecutor.executeWithLifecycle(request, () -> runStages(request));
    }

    public TaskRun persistTaskRun(
        WorktreeState state,
        WorktreeAllocation allocation,
        String instruction
    ) {
        return worktreeTaskExecutor.persistTaskRun(state, allocation, instruction);
    }

    public String resolveBaseCommit(String projectId, String taskId, Path executionRoot) {
        return worktreeTaskExecutor.resolveBaseCommit(projectId, taskId, executionRoot);
    }

    private WorktreeState runStages(WorktreeTaskExecutor.ExecutionRequest request) {
        Path repoRoot = request.repoRoot();
        Path executionRoot = request.executionRoot();
        WorktreeState initialState = request.initialState();
        TargetDir targetDir = Objects.requireNonNullElse(request.targetDir(), TargetDir.DEFAULT);
        DevAgentConfig effectiveConfig = Objects.requireNonNullElseGet(
            request.config(), () -> configLoader.loadForWorkspace(repoRoot)
        );
        String baseCommit = worktreeTaskExecutor.resolveEffectiveBaseCommit(request, initialState, executionRoot);

        CognitiveExecutionResult cognitiveResult = executeCognitiveStage(
            request, repoRoot, executionRoot, initialState, targetDir, baseCommit, effectiveConfig
        );
        if (nonNull(cognitiveResult) && !cognitiveResult.succeeded()) {
            return initialState.toBuilder()
                .status(TaskStatus.FAILED)
                .phase(TaskStatus.FAILED.name())
                .updatedAt(Instant.now())
                .lastMessage(Objects.requireNonNullElse(cognitiveResult.summaryMessage(), "Cognitive TDD execution failed"))
                .build();
        }

        WorktreeState buildOutcome = worktreeTaskExecutor.verifyWorkspaceBuild(
            repoRoot, executionRoot, initialState, targetDir
        );
        if (buildOutcome.status() != TaskStatus.COMPLETED) {
            return buildOutcome;
        }

        RemoteDeliveryOutcome deliveryOutcome = executeRemoteDeliveryIfOnline(
            request, repoRoot, executionRoot, buildOutcome, baseCommit, targetDir, effectiveConfig
        );
        WorktreeState terminalOutcome = applyRemoteDeliveryOutcome(request, buildOutcome, deliveryOutcome);

        runRetrospectiveIfConfigured(
            request, repoRoot, executionRoot, terminalOutcome, effectiveConfig, cognitiveResult, deliveryOutcome
        );
        return terminalOutcome;
    }

    private CognitiveExecutionResult executeCognitiveStage(
        WorktreeTaskExecutor.ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState initialState,
        TargetDir targetDir,
        String baseCommit,
        DevAgentConfig effectiveConfig
    ) {
        if (isNull(cognitivePipeline)) {
            return null;
        }
        WorktreeState codingState = initialState.toBuilder()
            .status(TaskStatus.GREEN_PATCH)
            .phase(TaskStatus.GREEN_PATCH.name())
            .updatedAt(Instant.now())
            .lastMessage("Running cognitive planning and inner TDD loop")
            .build();
        worktreeTaskExecutor.writeHeartbeat(repoRoot, codingState);
        CognitiveContext context = contextLoader.load(repoRoot, executionRoot, request.instruction(), effectiveConfig);
        CognitiveExecutionResult cognitiveResult = cognitivePipeline.execute(
            CognitiveTddPipeline.PipelineRequest.builder()
                .repoRoot(repoRoot)
                .worktreePath(executionRoot)
                .taskId(TaskId.of(codingState.taskId()))
                .instruction(request.instruction())
                .context(context)
                .baseCommit(baseCommit)
                .targetDir(targetDir.value())
                .autoApprove(request.autoApprove())
                .offline(request.offline())
                .planApprovalHandler(request.planApprovalHandler())
                .config(effectiveConfig)
                .build()
        );
        if (nonNull(cognitiveResult) && nonNull(cognitiveResult.approvedPlanJson())) {
            worktreeTaskExecutor.persistTaskRun(
                codingState, request.allocation(), request.instruction(), cognitiveResult.approvedPlanJson()
            );
        }
        return cognitiveResult;
    }

    private RemoteDeliveryOutcome executeRemoteDeliveryIfOnline(
        WorktreeTaskExecutor.ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState buildOutcome,
        String baseCommit,
        TargetDir targetDir,
        DevAgentConfig effectiveConfig
    ) {
        if (isNull(remoteDeliveryOrchestrator) || request.offline()) {
            return null;
        }
        return remoteDeliveryOrchestrator.deliver(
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
    }

    private static WorktreeState applyRemoteDeliveryOutcome(
        WorktreeTaskExecutor.ExecutionRequest request,
        WorktreeState buildOutcome,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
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

    private void runRetrospectiveIfConfigured(
        WorktreeTaskExecutor.ExecutionRequest request,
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
        TaskRun savedRun = worktreeTaskExecutor.persistTaskRun(
            terminalOutcome, request.allocation(), request.instruction(), cognitiveResult.approvedPlanJson()
        );
        Long taskRunId = extractTaskRunId(savedRun);
        if (isNull(deliveryOutcome) || deliveryOutcome.skipped()) {
            worktreeTaskExecutor.commitPendingLocalChangesSafely(executionRoot, terminalOutcome.taskId());
        }
        String firstCandidateSha = cognitiveResult.firstCandidateSha();
        String initialPrSha = resolveInitialPrSha(firstCandidateSha, deliveryOutcome);
        String finalCommitSha = resolveFinalCommitSha(executionRoot, initialPrSha, deliveryOutcome);
        List<String> triggers = collectTriggers(cognitiveResult, deliveryOutcome);
        List<String> notes = collectNotes(cognitiveResult, deliveryOutcome);

        try {
            retrospectiveCoordinator.recordAndDistill(
                RetrospectiveDistillationService.DistillationRequest.builder()
                    .repoRoot(repoRoot)
                    .worktreePath(executionRoot)
                    .projectId(terminalOutcome.projectId())
                    .taskRunId(taskRunId)
                    .taskId(terminalOutcome.taskId())
                    .prNumber(extractPrNumber(deliveryOutcome))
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
        } catch (RuntimeException _) {
            // Non-blocking fallback so retrospective I/O errors never mask task completion
        }
    }

    private static Long extractTaskRunId(TaskRun savedRun) {
        if (nonNull(savedRun)) {
            return savedRun.id();
        }
        return null;
    }

    private static String resolveInitialPrSha(String firstCandidateSha, RemoteDeliveryOutcome deliveryOutcome) {
        if (nonNull(deliveryOutcome) && nonNull(deliveryOutcome.initialPrSha())) {
            return deliveryOutcome.initialPrSha();
        }
        return firstCandidateSha;
    }

    private String resolveFinalCommitSha(Path executionRoot, String initialPrSha, RemoteDeliveryOutcome deliveryOutcome) {
        if (nonNull(deliveryOutcome) && nonNull(deliveryOutcome.finalCommitSha())) {
            return deliveryOutcome.finalCommitSha();
        }
        return worktreeTaskExecutor.resolveCommitSafely(executionRoot, initialPrSha);
    }

    private static Integer extractPrNumber(RemoteDeliveryOutcome deliveryOutcome) {
        if (nonNull(deliveryOutcome) && nonNull(deliveryOutcome.pullRequest())) {
            return (int) deliveryOutcome.pullRequest().number();
        }
        return null;
    }

    private static int extractRemoteTurns(RemoteDeliveryOutcome deliveryOutcome) {
        if (nonNull(deliveryOutcome)) {
            return deliveryOutcome.remoteRemediationTurns();
        }
        return 0;
    }

    private static List<String> collectTriggers(
        CognitiveExecutionResult cognitiveResult,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
        Set<String> triggers = new LinkedHashSet<>(cognitiveResult.triggerSources());
        if (nonNull(deliveryOutcome)) {
            triggers.addAll(deliveryOutcome.triggerSources());
        }
        return List.copyOf(triggers);
    }

    private static List<String> collectNotes(
        CognitiveExecutionResult cognitiveResult,
        RemoteDeliveryOutcome deliveryOutcome
    ) {
        List<String> notes = new ArrayList<>(cognitiveResult.remediationNotes());
        if (nonNull(deliveryOutcome) && !deliveryOutcome.skipped() && nonNull(deliveryOutcome.summaryMessage())) {
            notes.add(deliveryOutcome.summaryMessage());
        }
        return List.copyOf(notes);
    }
}
