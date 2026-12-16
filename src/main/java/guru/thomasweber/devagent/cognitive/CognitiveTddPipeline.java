package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.CognitiveContext;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.GateVerdict;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.workspace.WorktreeVerificationService;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import lombok.Builder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Coordinates the multi-stage cognitive loop inside an isolated worktree:
 * inner TDD synthesis, pre-commit gating delegation, candidate snapshotting,
 * and internal {@link ArchitectGatekeeper} review (ADR-015, ADR-016, ADR-017, ADR-018).
 */
@ApplicationScoped
@RegisterForReflection
public class CognitiveTddPipeline {

    private final CognitivePlanner cognitivePlanner;
    private final CognitiveCodeStepRunner codeStepRunner;
    private final ArchitectGatekeeper architectGatekeeper;
    private final LoopCircuitBreaker circuitBreaker;
    private final WorktreeVerificationService verificationService;
    private final Event<UiEvent> uiEvents;

    @Inject
    public CognitiveTddPipeline(
        CognitivePlanner cognitivePlanner,
        CognitiveCodeStepRunner codeStepRunner,
        ArchitectGatekeeper architectGatekeeper,
        LoopCircuitBreaker circuitBreaker,
        WorktreeVerificationService verificationService,
        Event<UiEvent> uiEvents
    ) {
        this.cognitivePlanner = Objects.requireNonNull(cognitivePlanner, "cognitivePlanner must not be null");
        this.codeStepRunner = Objects.requireNonNull(codeStepRunner, "codeStepRunner must not be null");
        this.architectGatekeeper = architectGatekeeper;
        this.circuitBreaker = circuitBreaker;
        this.verificationService = Objects.requireNonNull(verificationService, "verificationService must not be null");
        this.uiEvents = uiEvents;
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record PipelineRequest(
        Path repoRoot,
        Path worktreePath,
        TaskId taskId,
        String instruction,
        CognitiveContext context,
        String baseCommit,
        String targetDir,
        boolean autoApprove,
        boolean offline,
        Predicate<ImplementationPlan> planApprovalHandler,
        DevAgentConfig config
    ) {
        public PipelineRequest {
            Objects.requireNonNull(taskId, "taskId must not be null");
            context = Objects.requireNonNullElseGet(context, CognitiveContext::empty);
        }
    }

    public CognitiveExecutionResult execute(PipelineRequest request) {
        CognitivePlanner.PlanDraftResult planDraft = cognitivePlanner.draftAndSerialize(
            request.taskId(), request.instruction(), request.context()
        );
        ImplementationProgress progress = new ImplementationProgress(request, planDraft.approvedPlanJson());

        if (!confirmPlanIfApproved(request, planDraft.plan())) {
            return progress.failed("Execution declined by developer during plan review.");
        }

        return executeVerificationAndReview(progress, resolveExecutionSteps(planDraft.plan(), request.instruction()));
    }

    private CognitiveExecutionResult executeVerificationAndReview(ImplementationProgress progress, List<String> steps) {
        Optional<String> tddFailure = runInnerTddSteps(progress, steps);
        if (tddFailure.isPresent()) {
            return progress.failed(tddFailure.get());
        }

        PipelineRequest request = progress.request;
        try {
            Optional<String> preCommitError = verificationService.evaluatePreCommitGate(
                request.taskId(), request.worktreePath(), request.baseCommit(), request.config(), request.offline()
            );
            if (preCommitError.isPresent()) {
                return progress.failed(preCommitError.get());
            }

            progress.recordFirstCandidateSha(
                verificationService.captureCandidateSnapshot(request.worktreePath(), request.baseCommit())
            );
            return runInternalArchitectReviewLoop(progress);
        } catch (IllegalStateException e) {
            return progress.failed(Objects.requireNonNullElse(e.getMessage(), "Cognitive TDD pipeline failed"));
        }
    }

    private Optional<String> runInnerTddSteps(ImplementationProgress progress, List<String> steps) {
        PipelineRequest request = progress.request;
        TaskId taskId = request.taskId();
        for (int i = 0; i < steps.size(); i++) {
            String step = steps.get(i);
            String stepFeedback = "";
            boolean stepGreen = false;
            for (int attempt = 0; attempt <= progress.maxRetries; attempt++) {
                String prompt = "Task: " + request.instruction() + "\nStep " + (i + 1) + "/" + steps.size() + ": " + step + stepFeedback;
                codeStepRunner.executeStep(taskId, prompt, request.context());

                Optional<String> buildError = verificationService.verifyCompileAndTest(
                    taskId, request.worktreePath(), request.targetDir()
                );
                if (buildError.isEmpty()) {
                    circuitBreaker.recordSuccess(taskId.value());
                    stepGreen = true;
                    break;
                }
                LoopAction action = circuitBreaker.recordFailure(taskId.value(), buildError.get(), request.worktreePath());
                if (action == LoopAction.TRIP_AND_HALT) {
                    return Optional.of("Inner TDD loop halted by circuit breaker: " + buildError.get());
                }
                stepFeedback = buildLoopFeedback(action, buildError.get());
            }
            if (!stepGreen) {
                return Optional.of("Inner TDD retries exhausted on step: " + step);
            }
        }
        return Optional.empty();
    }

    private CognitiveExecutionResult runInternalArchitectReviewLoop(ImplementationProgress progress) {
        PipelineRequest request = progress.request;
        String taskId = request.taskId().value();

        for (int attempt = 0; attempt <= progress.maxRetries; attempt++) {
            String diff = verificationService.computeDiff(request.worktreePath(), request.baseCommit());
            if (diff.isBlank()) {
                return progress.succeeded("Cognitive TDD pipeline completed cleanly");
            }

            GateVerdict verdict = architectGatekeeper.evaluate(diff, request.context().adrs());
            if (isNull(verdict) || verdict.approved()) {
                circuitBreaker.recordSuccess(taskId);
                return progress.succeeded(resolveApprovalSummary(verdict));
            }

            String rejectionDetail = formatRejectionDetail(verdict);
            progress.recordGatekeeperRejection(rejectionDetail);
            emitGatekeeperWarning(taskId, rejectionDetail);

            if (attempt == progress.maxRetries) {
                return progress.failed(
                    "ArchitectGatekeeper rejected diff after " + progress.internalReviewTurns + " turn(s): " + verdict.summary()
                );
            }
            Optional<String> remediationHalt = remediateGatekeeperRejection(progress, rejectionDetail);
            if (remediationHalt.isPresent()) {
                return progress.failed(remediationHalt.get());
            }
        }

        return progress.failed("ArchitectGatekeeper remediation exhausted");
    }

    private Optional<String> remediateGatekeeperRejection(ImplementationProgress progress, String rejectionDetail) {
        PipelineRequest request = progress.request;
        TaskId taskId = request.taskId();
        LoopAction action = circuitBreaker.recordFailure(taskId.value(), rejectionDetail, request.worktreePath());
        if (action == LoopAction.TRIP_AND_HALT) {
            return Optional.of("ArchitectGatekeeper remediation halted by circuit breaker");
        }
        String fixPrompt = "Resolve the following Architectural Gatekeeper violations:\n"
            + rejectionDetail
            + buildLoopFeedback(action, "");
        codeStepRunner.executeStep(taskId, fixPrompt, request.context());

        Optional<String> buildError = verificationService.verifyCompileAndTest(
            taskId, request.worktreePath(), request.targetDir()
        );
        if (buildError.isPresent()) {
            Optional<String> buildHaltedReason = healPostGatekeeperBuild(progress, buildError.get());
            if (buildHaltedReason.isPresent()) {
                return buildHaltedReason;
            }
        }
        return verificationService.evaluatePreCommitGate(
            taskId, request.worktreePath(), request.baseCommit(), request.config(), request.offline()
        );
    }

    private Optional<String> healPostGatekeeperBuild(
        ImplementationProgress progress,
        String initialBuildError
    ) {
        PipelineRequest request = progress.request;
        TaskId taskId = request.taskId();
        Optional<String> buildError = Optional.of(initialBuildError);
        for (int buildAttempt = 0; buildAttempt < progress.maxRetries && buildError.isPresent(); buildAttempt++) {
            progress.recordBuildNote(buildError.get());
            LoopAction buildAction = circuitBreaker.recordFailure(
                taskId.value(), buildError.get(), request.worktreePath()
            );
            if (buildAction == LoopAction.TRIP_AND_HALT) {
                return Optional.of("Post-gatekeeper build remediation halted by circuit breaker: " + buildError.get());
            }
            String buildFixPrompt = "Fix the following build/test failure introduced during architectural remediation:"
                + buildLoopFeedback(buildAction, buildError.get());
            codeStepRunner.executeStep(taskId, buildFixPrompt, request.context());
            buildError = verificationService.verifyCompileAndTest(
                taskId, request.worktreePath(), request.targetDir()
            );
            if (buildError.isEmpty()) {
                circuitBreaker.recordSuccess(taskId.value());
            }
        }
        if (buildError.isPresent()) {
            return Optional.of("Post-gatekeeper build retries exhausted: " + buildError.get());
        }
        return Optional.empty();
    }

    private void emitGatekeeperWarning(String taskId, String detail) {
        if (nonNull(uiEvents)) {
            uiEvents.fire(UiEvent.warn(taskId, CognitivePhase.GATEKEEPER.name(), detail));
        }
    }

    private static String resolveApprovalSummary(GateVerdict verdict) {
        if (nonNull(verdict)) {
            return verdict.summary();
        }
        return "Approved by ArchitectGatekeeper";
    }

    private static boolean confirmPlanIfApproved(PipelineRequest request, ImplementationPlan plan) {
        if (request.autoApprove()) {
            return true;
        }
        if (nonNull(request.planApprovalHandler())) {
            return request.planApprovalHandler().test(plan);
        }
        return false;
    }

    private static List<String> resolveExecutionSteps(ImplementationPlan plan, String instruction) {
        if (plan.phases().isEmpty()) {
            return List.of(instruction);
        }
        return plan.phases();
    }

    private static String formatRejectionDetail(GateVerdict verdict) {
        StringBuilder sb = new StringBuilder(Objects.requireNonNullElse(verdict.summary(), "Rejected"));
        if (!verdict.violations().isEmpty()) {
            sb.append(" Violations: ").append(String.join("; ", verdict.violations()));
        }
        if (!verdict.recommendations().isEmpty()) {
            sb.append(" Recommendations: ").append(String.join("; ", verdict.recommendations()));
        }
        return sb.toString();
    }

    private static String buildLoopFeedback(LoopAction action, String errorDetail) {
        StringBuilder sb = new StringBuilder();
        if (action == LoopAction.INJECT_WARNING) {
            sb.append("\nWARNING: Repeating error signature detected; change your approach.");
        } else if (action == LoopAction.ROLLBACK_AND_PIVOT) {
            sb.append("\nROLLBACK & PIVOT: Oscillating loop rolled back; choose a fundamentally different strategy.");
        }
        if (nonNull(errorDetail) && !errorDetail.isBlank()) {
            sb.append("\nDiagnostic output:\n").append(errorDetail);
        }
        return sb.toString();
    }

    private static final class ImplementationProgress {

        private static final int DEFAULT_MAX_RETRIES = 3;

        private final PipelineRequest request;
        private final int maxRetries;
        private final String approvedPlanJson;
        private String firstCandidateSha = "";
        private int internalReviewTurns;
        private final Set<String> triggerSources = new LinkedHashSet<>();
        private final List<String> remediationNotes = new ArrayList<>();

        private ImplementationProgress(PipelineRequest request, String approvedPlanJson) {
            this.request = request;
            this.maxRetries = resolveMaxRetries(request.config());
            this.approvedPlanJson = approvedPlanJson;
        }

        private void recordFirstCandidateSha(String sha) {
            this.firstCandidateSha = sha;
        }

        private void recordGatekeeperRejection(String rejectionDetail) {
            this.internalReviewTurns++;
            this.triggerSources.add("ARCHITECT_GATE");
            this.remediationNotes.add("ArchitectGatekeeper rejection #" + internalReviewTurns + ": " + rejectionDetail);
        }

        private void recordBuildNote(String buildError) {
            this.remediationNotes.add("Post-gatekeeper build issue: " + buildError);
        }

        private CognitiveExecutionResult succeeded(String summaryMessage) {
            return buildResult(true, summaryMessage);
        }

        private CognitiveExecutionResult failed(String summaryMessage) {
            return buildResult(false, summaryMessage);
        }

        private CognitiveExecutionResult buildResult(boolean succeeded, String summaryMessage) {
            return CognitiveExecutionResult.builder()
                .succeeded(succeeded)
                .approvedPlanJson(approvedPlanJson)
                .firstCandidateSha(firstCandidateSha)
                .internalReviewTurns(internalReviewTurns)
                .triggerSources(List.copyOf(triggerSources))
                .remediationNotes(List.copyOf(remediationNotes))
                .summaryMessage(summaryMessage)
                .build();
        }

        private static int resolveMaxRetries(DevAgentConfig config) {
            if (nonNull(config) && nonNull(config.budget())) {
                return Math.max(0, config.budget().maxSelfHealingRetries());
            }
            return DEFAULT_MAX_RETRIES;
        }
    }
}
