package guru.thomasweber.devagent.cognitive;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.CognitiveExecutionResult;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiagnosticLevel;
import guru.thomasweber.devagent.model.GateVerdict;
import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.model.TokenDeltaEvent;
import guru.thomasweber.devagent.model.ToolStartedEvent;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.PreCommitGateService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.UiEventPublisher;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Coordinates the multi-stage cognitive loop inside an isolated worktree:
 * planning, inner TDD synthesis, zero-binary pre-commit security gating,
 * {@code first_candidate_sha} snapshotting, and internal {@link ArchitectGatekeeper} review (ADR-015, ADR-016, ADR-017, ADR-018).
 */
@ApplicationScoped
@RegisterForReflection
public class CognitiveTddPipeline {

    private final FullStackPlannerAiService plannerAiService;
    private final FullStackCodeSynthesizerAiService coderAiService;
    private final ArchitectGatekeeper architectGatekeeper;
    private final PreCommitGateService preCommitGateService;
    private final BackendBuildService buildService;
    private final GitWorktreeService gitWorktreeService;
    private final LoopCircuitBreaker circuitBreaker;
    private final CognitiveContextLoader contextLoader;
    private final UiEventPublisher uiEventPublisher;
    private final ObjectMapper objectMapper;
    private final SecretRedactionFilter secretFilter = new SecretRedactionFilter();

    @Inject
    public CognitiveTddPipeline(
        FullStackPlannerAiService plannerAiService,
        FullStackCodeSynthesizerAiService coderAiService,
        ArchitectGatekeeper architectGatekeeper,
        PreCommitGateService preCommitGateService,
        BackendBuildService buildService,
        GitWorktreeService gitWorktreeService,
        LoopCircuitBreaker circuitBreaker,
        CognitiveContextLoader contextLoader,
        UiEventPublisher uiEventPublisher,
        ObjectMapper objectMapper
    ) {
        this.plannerAiService = plannerAiService;
        this.coderAiService = coderAiService;
        this.architectGatekeeper = architectGatekeeper;
        this.preCommitGateService = preCommitGateService;
        this.buildService = buildService;
        this.gitWorktreeService = gitWorktreeService;
        this.circuitBreaker = circuitBreaker;
        this.contextLoader = contextLoader;
        this.uiEventPublisher = Objects.requireNonNullElseGet(uiEventPublisher, UiEventPublisher::new);
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record PipelineRequest(
        Path repoRoot,
        Path worktreePath,
        WorktreeState state,
        String instruction,
        String baseCommit,
        String targetDir,
        boolean autoApprove,
        boolean offline,
        Predicate<ImplementationPlan> planApprovalHandler,
        DevAgentConfig config
    ) {
    }

    public CognitiveExecutionResult execute(PipelineRequest request) {
        String taskId = request.state().taskId();
        CognitiveContextLoader.CognitiveContext context = contextLoader.load(
            request.repoRoot(), request.worktreePath(), request.instruction(), request.config()
        );

        ImplementationPlan plan = runPlanningStage(taskId, request.instruction(), context);
        ImplementationProgress progress = new ImplementationProgress(request, context, serializePlan(plan));

        if (!confirmPlanIfApproved(request, plan)) {
            return progress.failed("Execution declined by developer during plan review.");
        }

        return executeVerificationAndReview(progress, resolveExecutionSteps(plan, request.instruction()));
    }

    private CognitiveExecutionResult executeVerificationAndReview(ImplementationProgress progress, List<String> steps) {
        String tddFailure = runInnerTddSteps(progress, steps);
        if (nonNull(tddFailure)) {
            return progress.failed(tddFailure);
        }

        try {
            String preCommitError = runPreCommitGate(progress);
            if (nonNull(preCommitError)) {
                return progress.failed(preCommitError);
            }

            progress.recordFirstCandidateSha(captureFirstCandidateSha(progress.request));
            return runInternalArchitectReviewLoop(progress);
        } catch (IllegalStateException e) {
            return progress.failed(e.getMessage());
        }
    }

    private ImplementationPlan runPlanningStage(
        String taskId,
        String instruction,
        CognitiveContextLoader.CognitiveContext ctx
    ) {
        emitDiagnostic(taskId, CognitivePhase.PLANNING.name(), DiagnosticLevel.INFO, "Generating phased implementation plan");
        uiEventPublisher.publish(ToolStartedEvent.builder()
            .taskId(taskId)
            .phase(CognitivePhase.PLANNING.name())
            .toolName("FullStackPlannerAiService")
            .targetSummary("Draft implementation DAG")
            .timestamp(Instant.now())
            .build());
        LlmTelemetryRecorder.startCapture();
        ImplementationPlan plan;
        LlmTelemetryRecorder.TokenTelemetry telemetry;
        try {
            plan = plannerAiService.draftPlan(
                ArchitectGatekeeper.sanitizeXmlPromptData(Objects.requireNonNullElse(instruction, ""), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(ctx.rulesContext(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(ctx.formattedAdrs(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(ctx.frameworkGuidance(), secretFilter)
            );
            telemetry = LlmTelemetryRecorder.consumeCapture();
        } finally {
            LlmTelemetryRecorder.clear();
        }
        String modelName = "planner";
        int promptTokens = 0;
        int completionTokens = 0;
        if (nonNull(telemetry)) {
            if (nonNull(telemetry.modelName()) && !telemetry.modelName().isBlank()) {
                modelName = telemetry.modelName();
            }
            promptTokens = telemetry.promptTokens();
            completionTokens = telemetry.completionTokens();
        }
        uiEventPublisher.publish(CostUpdatedEvent.builder()
            .taskId(taskId)
            .cognitivePhase(CognitivePhase.PLANNING.name())
            .modelName(modelName)
            .promptTokens(promptTokens)
            .completionTokens(completionTokens)
            .costUsd(BigDecimal.ZERO)
            .cacheHit(false)
            .timestamp(Instant.now())
            .build());
        return Objects.requireNonNullElseGet(plan, () -> ImplementationPlan.builder().summary(instruction).build());
    }

    private String runInnerTddSteps(ImplementationProgress progress, List<String> steps) {
        PipelineRequest request = progress.request;
        String taskId = progress.taskId;
        for (int i = 0; i < steps.size(); i++) {
            String step = steps.get(i);
            String stepFeedback = "";
            boolean stepGreen = false;
            for (int attempt = 0; attempt <= progress.maxRetries; attempt++) {
                String prompt = "Task: " + request.instruction() + "\nStep " + (i + 1) + "/" + steps.size() + ": " + step + stepFeedback;
                invokeCoderStep(taskId, prompt, progress.context);

                String buildError = verifyCompileAndTest(taskId, request.worktreePath(), request.targetDir());
                if (isNull(buildError)) {
                    circuitBreaker.recordSuccess(taskId);
                    stepGreen = true;
                    break;
                }
                LoopAction action = circuitBreaker.recordFailure(taskId, buildError, request.worktreePath());
                if (action == LoopAction.TRIP_AND_HALT) {
                    return "Inner TDD loop halted by circuit breaker: " + buildError;
                }
                stepFeedback = buildLoopFeedback(action, buildError);
            }
            if (!stepGreen) {
                return "Inner TDD retries exhausted on step: " + step;
            }
        }
        return null;
    }

    private CognitiveExecutionResult runInternalArchitectReviewLoop(ImplementationProgress progress) {
        PipelineRequest request = progress.request;
        String taskId = progress.taskId;

        for (int attempt = 0; attempt <= progress.maxRetries; attempt++) {
            String diff = computeDiff(request.worktreePath(), request.baseCommit());
            if (diff.isBlank()) {
                return progress.succeeded("Cognitive TDD pipeline completed cleanly");
            }

            GateVerdict verdict = architectGatekeeper.evaluate(diff, progress.context.adrs());
            if (isNull(verdict) || verdict.approved()) {
                circuitBreaker.recordSuccess(taskId);
                return progress.succeeded(resolveApprovalSummary(verdict));
            }

            String rejectionDetail = formatRejectionDetail(verdict);
            progress.recordGatekeeperRejection(rejectionDetail);
            emitDiagnostic(taskId, CognitivePhase.GATEKEEPER.name(), DiagnosticLevel.WARN, rejectionDetail);

            if (attempt == progress.maxRetries) {
                return progress.failed(
                    "ArchitectGatekeeper rejected diff after " + progress.internalReviewTurns + " turn(s): " + verdict.summary()
                );
            }
            String remediationHalt = remediateGatekeeperRejection(progress, rejectionDetail);
            if (nonNull(remediationHalt)) {
                return progress.failed(remediationHalt);
            }
        }

        return progress.failed("ArchitectGatekeeper remediation exhausted");
    }

    private String remediateGatekeeperRejection(ImplementationProgress progress, String rejectionDetail) {
        PipelineRequest request = progress.request;
        String taskId = progress.taskId;
        LoopAction action = circuitBreaker.recordFailure(taskId, rejectionDetail, request.worktreePath());
        if (action == LoopAction.TRIP_AND_HALT) {
            return "ArchitectGatekeeper remediation halted by circuit breaker";
        }
        String fixPrompt = "Resolve the following Architectural Gatekeeper violations:\n"
            + rejectionDetail
            + buildLoopFeedback(action, "");
        invokeCoderStep(taskId, fixPrompt, progress.context);

        String buildError = verifyCompileAndTest(taskId, request.worktreePath(), request.targetDir());
        String buildHaltedReason = healPostGatekeeperBuild(progress, buildError);
        if (nonNull(buildHaltedReason)) {
            return buildHaltedReason;
        }
        return runPreCommitGate(progress);
    }

    private static String resolveApprovalSummary(GateVerdict verdict) {
        if (nonNull(verdict)) {
            return verdict.summary();
        }
        return "Approved by ArchitectGatekeeper";
    }

    private String healPostGatekeeperBuild(ImplementationProgress progress, String initialBuildError) {
        PipelineRequest request = progress.request;
        String taskId = progress.taskId;
        String buildError = initialBuildError;
        for (int buildAttempt = 0; buildAttempt < progress.maxRetries && nonNull(buildError); buildAttempt++) {
            progress.recordBuildNote(buildError);
            LoopAction buildAction = circuitBreaker.recordFailure(taskId, buildError, request.worktreePath());
            if (buildAction == LoopAction.TRIP_AND_HALT) {
                return "Post-gatekeeper build remediation halted by circuit breaker: " + buildError;
            }
            String buildFixPrompt = "Fix the following build/test failure introduced during architectural remediation:"
                + buildLoopFeedback(buildAction, buildError);
            invokeCoderStep(taskId, buildFixPrompt, progress.context);
            buildError = verifyCompileAndTest(taskId, request.worktreePath(), request.targetDir());
            if (isNull(buildError)) {
                circuitBreaker.recordSuccess(taskId);
            }
        }
        if (nonNull(buildError)) {
            return "Post-gatekeeper build retries exhausted: " + buildError;
        }
        return null;
    }

    private void invokeCoderStep(String taskId, String prompt, CognitiveContextLoader.CognitiveContext ctx) {
        uiEventPublisher.publish(ToolStartedEvent.builder()
            .taskId(taskId)
            .phase(CognitivePhase.CODER.name())
            .toolName("FullStackCodeSynthesizerAiService")
            .targetSummary("Synthesizing TDD step")
            .timestamp(Instant.now())
            .build());
        LlmTelemetryRecorder.startCapture();
        String output;
        LlmTelemetryRecorder.TokenTelemetry telemetry;
        try {
            output = coderAiService.executeImplementationStep(
                taskId,
                ArchitectGatekeeper.sanitizeXmlPromptData(prompt, secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(ctx.rulesContext(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(ctx.formattedAdrs(), secretFilter),
                ArchitectGatekeeper.sanitizeXmlPromptData(ctx.frameworkGuidance(), secretFilter)
            );
            telemetry = LlmTelemetryRecorder.consumeCapture();
        } finally {
            LlmTelemetryRecorder.clear();
        }
        if (nonNull(telemetry)) {
            String defaultCoder = "coder";
            String coderModel = Objects.requireNonNullElse(telemetry.modelName(), defaultCoder);
            if (coderModel.isBlank()) {
                coderModel = defaultCoder;
            }
            uiEventPublisher.publish(CostUpdatedEvent.builder()
                .taskId(taskId)
                .cognitivePhase(CognitivePhase.CODER.name())
                .modelName(coderModel)
                .promptTokens(telemetry.promptTokens())
                .completionTokens(telemetry.completionTokens())
                .costUsd(BigDecimal.ZERO)
                .cacheHit(false)
                .timestamp(Instant.now())
                .build());
        }
        if (nonNull(output) && !output.isBlank()) {
            uiEventPublisher.publish(TokenDeltaEvent.builder()
                .taskId(taskId)
                .phase(CognitivePhase.CODER.name())
                .modelName("coder")
                .deltaText(output)
                .timestamp(Instant.now())
                .build());
        }
    }

    private String verifyCompileAndTest(String taskId, Path worktreePath, String targetDir) {
        if (isNull(buildService) || !buildService.hasApplicableBuildSystem(worktreePath)) {
            return null;
        }
        emitDiagnostic(taskId, CognitivePhase.CODER.name(), DiagnosticLevel.INFO, "Compiling and running local tests");
        SanitizedLog compileLog = buildService.compile(worktreePath, null, targetDir);
        if (nonNull(compileLog) && (compileLog.exitCode() != 0 || compileLog.hasErrors())) {
            return formatBuildErrors("Compilation failed", compileLog);
        }
        SanitizedLog testLog = buildService.test(worktreePath, null, "*Test", targetDir);
        if (nonNull(testLog) && (testLog.exitCode() != 0 || testLog.hasErrors())) {
            return formatBuildErrors("Tests failed", testLog);
        }
        return null;
    }

    private String runPreCommitGate(ImplementationProgress progress) {
        if (isNull(preCommitGateService)) {
            return null;
        }
        PipelineRequest request = progress.request;
        String diff = computeDiff(request.worktreePath(), request.baseCommit());
        PreCommitGateService.PreCommitGateResult gateResult = preCommitGateService.evaluate(
            progress.taskId, request.worktreePath(), diff, request.config(), request.offline()
        );
        if (!gateResult.passed()) {
            return gateResult.summary();
        }
        return null;
    }

    private String captureFirstCandidateSha(PipelineRequest request) {
        if (isNull(gitWorktreeService) || isNull(request.worktreePath())) {
            return Objects.requireNonNullElse(request.baseCommit(), "HEAD");
        }
        try {
            return gitWorktreeService.createCandidateSnapshot(request.worktreePath());
        } catch (RuntimeException _) {
            return Objects.requireNonNullElse(request.baseCommit(), "HEAD");
        }
    }

    private String computeDiff(Path worktreePath, String baseCommit) {
        if (isNull(gitWorktreeService) || isNull(worktreePath)) {
            return "";
        }
        if (isNull(baseCommit) || baseCommit.isBlank()) {
            throw new IllegalStateException("Cannot compute diff in Git worktree without a resolved baseCommit: " + worktreePath);
        }
        return Objects.requireNonNullElse(gitWorktreeService.computeDiffAgainstBase(worktreePath, baseCommit), "");
    }

    private void emitDiagnostic(String taskId, String phase, DiagnosticLevel level, String message) {
        uiEventPublisher.publish(DiagnosticEvent.builder()
            .taskId(taskId)
            .phase(phase)
            .level(level)
            .message(message)
            .timestamp(Instant.now())
            .build());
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

    private String serializePlan(ImplementationPlan plan) {
        try {
            return objectMapper.writeValueAsString(plan);
        } catch (JsonProcessingException _) {
            return "{}";
        }
    }

    private static List<String> resolveExecutionSteps(ImplementationPlan plan, String instruction) {
        if (plan.phases().isEmpty()) {
            return List.of(instruction);
        }
        return plan.phases();
    }

    private static final class ImplementationProgress {

        private static final int DEFAULT_MAX_RETRIES = 3;

        private final String taskId;
        private final PipelineRequest request;
        private final CognitiveContextLoader.CognitiveContext context;
        private final int maxRetries;
        private final String approvedPlanJson;
        private String firstCandidateSha;
        private int internalReviewTurns;
        private final Set<String> triggerSources = new LinkedHashSet<>();
        private final List<String> remediationNotes = new ArrayList<>();

        private ImplementationProgress(
            PipelineRequest request,
            CognitiveContextLoader.CognitiveContext context,
            String approvedPlanJson
        ) {
            this.taskId = request.state().taskId();
            this.request = request;
            this.context = context;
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

    private static String formatBuildErrors(String prefix, SanitizedLog log) {
        if (log.errorLines().isEmpty()) {
            return prefix + " (exit code " + log.exitCode() + ")";
        }
        return prefix + ": " + String.join(" | ", log.errorLines().stream().limit(5).toList());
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
}
