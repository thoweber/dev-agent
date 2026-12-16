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
import org.jboss.logging.Logger;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static java.util.Objects.nonNull;

/**
 * Application-layer coordinator orchestrating cognitive TDD synthesis, isolated build verification,
 * remote PR delivery, and retrospective learning atop {@link WorktreeTaskExecutor} (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class FeatureLifecycleCoordinator {

    private static final Logger LOG = Logger.getLogger(FeatureLifecycleCoordinator.class);

    private final WorktreeTaskExecutor worktreeTaskExecutor;
    private final CognitiveContextLoader contextLoader;
    private final Optional<CognitiveTddPipeline> cognitivePipeline;
    private final Optional<RemoteDeliveryOrchestrator> remoteDeliveryOrchestrator;
    private final Optional<RetrospectiveLearningCoordinator> retrospectiveCoordinator;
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
        this.cognitivePipeline = Optional.ofNullable(cognitivePipeline);
        this.remoteDeliveryOrchestrator = Optional.ofNullable(remoteDeliveryOrchestrator);
        this.retrospectiveCoordinator = Optional.ofNullable(retrospectiveCoordinator);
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
            Objects.requireNonNullElseGet(configLoader, DevAgentConfigLoader::new)
        );
    }

    public FeatureLifecycleCoordinator(WorktreeTaskExecutor worktreeTaskExecutor) {
        this.worktreeTaskExecutor = Objects.requireNonNull(worktreeTaskExecutor, "worktreeTaskExecutor must not be null");
        this.contextLoader = new CognitiveContextLoader();
        this.cognitivePipeline = Optional.empty();
        this.remoteDeliveryOrchestrator = Optional.empty();
        this.retrospectiveCoordinator = Optional.empty();
        this.configLoader = new DevAgentConfigLoader();
    }

    public WorktreeState execute(WorktreeTaskExecutor.ExecutionRequest request) {
        if (cognitivePipeline.isEmpty() && remoteDeliveryOrchestrator.isEmpty() && retrospectiveCoordinator.isEmpty()) {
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

    public Optional<String> resolveBaseCommit(String projectId, String taskId, Path executionRoot) {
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
        String baseCommit = worktreeTaskExecutor.resolveEffectiveBaseCommit(request, initialState, executionRoot)
            .orElse("");

        Optional<CognitiveExecutionResult> cognitiveResultOpt = executeCognitiveStage(
            request, repoRoot, executionRoot, initialState, targetDir, baseCommit, effectiveConfig
        );
        if (cognitiveResultOpt.isPresent() && !cognitiveResultOpt.get().succeeded()) {
            return initialState.toBuilder()
                .status(TaskStatus.FAILED)
                .phase(TaskStatus.FAILED.name())
                .updatedAt(Instant.now())
                .lastMessage(Objects.requireNonNullElse(cognitiveResultOpt.get().summaryMessage(), "Cognitive TDD execution failed"))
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

        if (cognitiveResultOpt.isPresent() && retrospectiveCoordinator.isPresent()) {
            RemoteDeliveryOutcome effectiveDelivery = deliveryOutcomeOpt.orElseGet(
                () -> RemoteDeliveryOutcome.builder().skipped(true).build()
            );
            runRetrospectiveIfConfigured(
                request,
                repoRoot,
                executionRoot,
                terminalOutcome,
                effectiveConfig,
                cognitiveResultOpt.get(),
                effectiveDelivery
            );
        }
        return terminalOutcome;
    }

    private Optional<CognitiveExecutionResult> executeCognitiveStage(
        WorktreeTaskExecutor.ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState initialState,
        TargetDir targetDir,
        String baseCommit,
        DevAgentConfig effectiveConfig
    ) {
        if (cognitivePipeline.isEmpty()) {
            return Optional.empty();
        }
        WorktreeState codingState = initialState.toBuilder()
            .status(TaskStatus.GREEN_PATCH)
            .phase(TaskStatus.GREEN_PATCH.name())
            .updatedAt(Instant.now())
            .lastMessage("Running cognitive planning and inner TDD loop")
            .build();
        worktreeTaskExecutor.writeHeartbeat(repoRoot, codingState);
        CognitiveContext context = contextLoader.load(repoRoot, executionRoot, request.instruction(), effectiveConfig);
        Optional<CognitiveExecutionResult> resultOpt = Optional.ofNullable(
            cognitivePipeline.get().execute(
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
            )
        );
        resultOpt
            .filter(cognitiveResult -> !cognitiveResult.approvedPlanJson().isBlank())
            .ifPresent(cognitiveResult -> worktreeTaskExecutor.persistTaskRun(
                codingState, request.allocation(), request.instruction(), cognitiveResult.approvedPlanJson()
            ));
        return resultOpt;
    }

    private Optional<RemoteDeliveryOutcome> executeRemoteDeliveryIfOnline(
        WorktreeTaskExecutor.ExecutionRequest request,
        Path repoRoot,
        Path executionRoot,
        WorktreeState buildOutcome,
        String baseCommit,
        TargetDir targetDir,
        DevAgentConfig effectiveConfig
    ) {
        if (remoteDeliveryOrchestrator.isEmpty() || request.offline()) {
            return Optional.empty();
        }
        return Optional.ofNullable(remoteDeliveryOrchestrator.get().deliver(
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
        if (nonNull(request.out()) && !deliveryOutcome.summaryMessage().isBlank()) {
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
        String lastMessage = buildOutcome.lastMessage();
        if (nonNull(request.out()) && !deliveryOutcome.summaryMessage().isBlank()) {
            lastMessage = deliveryOutcome.summaryMessage();
        }
        return buildOutcome.toBuilder()
            .status(TaskStatus.COMPLETED)
            .phase(TaskStatus.COMPLETED.name())
            .updatedAt(Instant.now())
            .lastMessage(lastMessage)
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
        Optional<TaskRun> savedRunOpt = worktreeTaskExecutor.persistTaskRun(
            terminalOutcome, request.allocation(), request.instruction(), cognitiveResult.approvedPlanJson()
        );
        Long taskRunId = savedRunOpt.map(TaskRun::id).orElse(null);
        if (deliveryOutcome.skipped()) {
            worktreeTaskExecutor.commitPendingLocalChangesSafely(executionRoot, terminalOutcome.taskId());
        }
        String firstCandidateSha = cognitiveResult.firstCandidateSha();
        String initialPrSha = resolveInitialPrSha(firstCandidateSha, deliveryOutcome);
        String finalCommitSha = resolveFinalCommitSha(executionRoot, initialPrSha, deliveryOutcome);
        List<String> triggers = collectTriggers(cognitiveResult, deliveryOutcome);
        List<String> notes = collectNotes(cognitiveResult, deliveryOutcome);

        try {
            retrospectiveCoordinator.orElseThrow().recordAndDistill(
                RetrospectiveDistillationService.DistillationRequest.builder()
                    .repoRoot(repoRoot)
                    .worktreePath(executionRoot)
                    .projectId(terminalOutcome.projectId())
                    .taskRunId(taskRunId)
                    .taskId(terminalOutcome.taskId())
                    .prNumber(extractPrNumber(deliveryOutcome).orElse(null))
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
        } catch (RuntimeException e) {
            LOG.warnf("Retrospective learning skipped for task %s (%s)", terminalOutcome.taskId(), e.getClass().getSimpleName());
            // Non-blocking fallback so retrospective I/O errors never mask task completion
        }
    }

    private static String resolveInitialPrSha(String firstCandidateSha, RemoteDeliveryOutcome deliveryOutcome) {
        if (!deliveryOutcome.initialPrSha().isBlank()) {
            return deliveryOutcome.initialPrSha();
        }
        return firstCandidateSha;
    }

    private String resolveFinalCommitSha(Path executionRoot, String initialPrSha, RemoteDeliveryOutcome deliveryOutcome) {
        if (!deliveryOutcome.finalCommitSha().isBlank()) {
            return deliveryOutcome.finalCommitSha();
        }
        return worktreeTaskExecutor.resolveCommitSafely(executionRoot, initialPrSha);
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
