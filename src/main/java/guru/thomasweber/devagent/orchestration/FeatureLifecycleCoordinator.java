package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.cognitive.CognitiveTddPipeline;
import guru.thomasweber.devagent.cognitive.RetrospectiveDistillationService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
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
    private final CognitiveTddPipeline cognitivePipeline;
    private final RemoteDeliveryOrchestrator remoteDeliveryOrchestrator;
    private final RetrospectiveLearningCoordinator retrospectiveCoordinator;
    private final DevAgentConfigLoader configLoader;

    @Inject
    public FeatureLifecycleCoordinator(
        WorktreeTaskExecutor worktreeTaskExecutor,
        CognitiveTddPipeline cognitivePipeline,
        RemoteDeliveryOrchestrator remoteDeliveryOrchestrator,
        RetrospectiveLearningCoordinator retrospectiveCoordinator,
        DevAgentConfigLoader configLoader
    ) {
        this.worktreeTaskExecutor = Objects.requireNonNullElseGet(worktreeTaskExecutor, WorktreeTaskExecutor::new);
        this.cognitivePipeline = cognitivePipeline;
        this.remoteDeliveryOrchestrator = remoteDeliveryOrchestrator;
        this.retrospectiveCoordinator = retrospectiveCoordinator;
        this.configLoader = Objects.requireNonNullElseGet(configLoader, DevAgentConfigLoader::new);
    }

    public FeatureLifecycleCoordinator(WorktreeTaskExecutor worktreeTaskExecutor) {
        this(worktreeTaskExecutor, null, null, null, new DevAgentConfigLoader());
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

        CognitiveExecutionResult cognitiveResult = null;
        if (nonNull(cognitivePipeline)) {
            WorktreeState codingState = initialState.toBuilder()
                .status(TaskStatus.GREEN_PATCH)
                .phase(TaskStatus.GREEN_PATCH.name())
                .updatedAt(Instant.now())
                .lastMessage("Running cognitive planning and inner TDD loop")
                .build();
            worktreeTaskExecutor.writeHeartbeat(repoRoot, codingState);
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
                    .planApprovalHandler(request.planApprovalHandler())
                    .config(effectiveConfig)
                    .build()
            );
            if (nonNull(cognitiveResult) && nonNull(cognitiveResult.approvedPlanJson())) {
                worktreeTaskExecutor.persistTaskRun(
                    codingState, request.allocation(), request.instruction(), cognitiveResult.approvedPlanJson()
                );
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

        WorktreeState buildOutcome = worktreeTaskExecutor.verifyWorkspaceBuild(
            repoRoot, executionRoot, initialState, targetDir
        );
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
        String approvedPlan = cognitiveResult.approvedPlanJson();
        TaskRun savedRun = worktreeTaskExecutor.persistTaskRun(
            terminalOutcome, request.allocation(), request.instruction(), approvedPlan
        );
        Long taskRunId = null;
        if (nonNull(savedRun)) {
            taskRunId = savedRun.id();
        }

        if (isNull(deliveryOutcome) || deliveryOutcome.skipped()) {
            worktreeTaskExecutor.commitPendingLocalChangesSafely(executionRoot, terminalOutcome.taskId());
        }

        String firstCandidateSha = cognitiveResult.firstCandidateSha();
        String initialPrSha = firstCandidateSha;
        if (nonNull(deliveryOutcome) && nonNull(deliveryOutcome.initialPrSha())) {
            initialPrSha = deliveryOutcome.initialPrSha();
        }
        String finalCommitSha = worktreeTaskExecutor.resolveCommitSafely(executionRoot, initialPrSha);
        if (nonNull(deliveryOutcome) && nonNull(deliveryOutcome.finalCommitSha())) {
            finalCommitSha = deliveryOutcome.finalCommitSha();
        }

        int remoteTurns = 0;
        Integer prNumber = null;
        if (nonNull(deliveryOutcome)) {
            remoteTurns = deliveryOutcome.remoteRemediationTurns();
            if (nonNull(deliveryOutcome.pullRequest())) {
                prNumber = (int) deliveryOutcome.pullRequest().number();
            }
        }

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
}
