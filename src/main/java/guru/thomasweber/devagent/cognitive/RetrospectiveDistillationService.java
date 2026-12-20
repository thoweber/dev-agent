package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.BudgetExceededException;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.ModelCostEstimator;
import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.RetrospectiveArtifactStore;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.Objects.nonNull;

/**
 * Executes the unified pre-push + post-push retrospective learning pipeline (ADR-017):
 * enforces the $0.00 clean-run fast skip, writes Markdown lessons to {@code .agents/lessons/},
 * and emits deduplicated {@code status: proposed} candidate rules to {@code .agents/rules/learned/}.
 */
@ApplicationScoped
@RegisterForReflection
public class RetrospectiveDistillationService {

    private static final String DEFAULT_MODEL_NAME = "architect-gate";

    private final ArchitectGatekeeper architectGatekeeper;
    private final GitWorktreeService gitWorktreeService;
    private final RetrospectiveArtifactStore artifactStore;
    private final @Nullable Event<UiEvent> uiEvents;

    @Inject
    public RetrospectiveDistillationService(
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService,
        RetrospectiveArtifactStore artifactStore,
        Event<UiEvent> uiEvents
    ) {
        this.architectGatekeeper = architectGatekeeper;
        this.gitWorktreeService = gitWorktreeService;
        this.artifactStore = artifactStore;
        this.uiEvents = uiEvents;
    }

    public RetrospectiveDistillationService(
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService,
        RetrospectiveArtifactStore artifactStore
    ) {
        this.architectGatekeeper = architectGatekeeper;
        this.gitWorktreeService = gitWorktreeService;
        this.artifactStore = artifactStore;
        this.uiEvents = null;
    }

    public RetrospectiveDistillationService(
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService
    ) {
        this(architectGatekeeper, gitWorktreeService, new RetrospectiveArtifactStore());
    }

    @RegisterForReflection
    @Getter
    @Accessors(fluent = true)
    @EqualsAndHashCode
    @ToString
    @Builder(toBuilder = true)
    public static final class DistillationRequest {

        private final Path repoRoot;
        private final Path worktreePath;
        private final ProjectId projectId;
        private final Long taskRunId;
        private final TaskId taskId;
        private final Integer prNumber;
        private final @Nullable CommitSha firstCandidateSha;
        private final @Nullable CommitSha initialPrSha;
        private final @Nullable CommitSha finalCommitSha;
        private final int internalReviewTurns;
        private final int remoteRemediationTurns;
        private final List<String> triggerSources;
        private final List<String> remediationNotes;
        private final DevAgentConfig.LearningConfig config;

        @SuppressWarnings({"java:S107", "java:S1144"})
        private DistillationRequest(
            Path repoRoot,
            Path worktreePath,
            ProjectId projectId,
            Long taskRunId,
            TaskId taskId,
            Integer prNumber,
            @Nullable CommitSha firstCandidateSha,
            @Nullable CommitSha initialPrSha,
            @Nullable CommitSha finalCommitSha,
            int internalReviewTurns,
            int remoteRemediationTurns,
            List<String> triggerSources,
            List<String> remediationNotes,
            DevAgentConfig.LearningConfig config
        ) {
            this.repoRoot = repoRoot;
            this.worktreePath = worktreePath;
            this.projectId = Objects.requireNonNull(projectId, "projectId must not be null");
            this.taskRunId = taskRunId;
            this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
            this.prNumber = prNumber;
            this.firstCandidateSha = firstCandidateSha;
            this.initialPrSha = initialPrSha;
            this.finalCommitSha = finalCommitSha;
            this.internalReviewTurns = internalReviewTurns;
            this.remoteRemediationTurns = remoteRemediationTurns;
            this.triggerSources = List.copyOf(triggerSources);
            this.remediationNotes = List.copyOf(remediationNotes);
            this.config = config;
        }

        public Optional<CommitSha> firstCandidateSha() {
            return Optional.ofNullable(firstCandidateSha);
        }

        public Optional<CommitSha> initialPrSha() {
            return Optional.ofNullable(initialPrSha);
        }

        public Optional<CommitSha> finalCommitSha() {
            return Optional.ofNullable(finalCommitSha);
        }
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record DistillationOutcome(
        boolean llmInvoked,
        LessonRetrospective retrospective,
        String modelName,
        int promptTokens,
        int completionTokens,
        BigDecimal costUsd
    ) {
        public DistillationOutcome {
            if (modelName.isBlank()) {
                modelName = DEFAULT_MODEL_NAME;
            }
        }

        public static DistillationOutcomeBuilder builder() {
            return new DistillationOutcomeBuilder()
                .retrospective(LessonRetrospective.builder().build())
                .modelName(DEFAULT_MODEL_NAME)
                .costUsd(BigDecimal.ZERO);
        }
    }

    public DistillationOutcome distill(DistillationRequest request) {
        DevAgentConfigLoader.validateWorkspaceLearningPolicy(request.config());
        Instant now = Instant.now();
        CommitSha firstSha = request.firstCandidateSha().orElseGet(() -> CommitSha.of("HEAD"));
        CommitSha initialPrSha = request.initialPrSha().orElse(firstSha);
        CommitSha finalSha = request.finalCommitSha().orElse(initialPrSha);
        CommitSpan commits = new CommitSpan(firstSha, initialPrSha, finalSha);

        boolean zeroTurns = request.internalReviewTurns() == 0 && request.remoteRemediationTurns() == 0;
        if (!request.config().enabled()
            || (request.config().cleanRunFastSkip() && (zeroTurns || firstSha.equals(finalSha)))) {
            return buildSkippedOutcome(request, commits, now);
        }

        Path diffRoot = request.worktreePath();
        String diff = gitWorktreeService.computeDiffBetween(diffRoot, firstSha.value(), finalSha.value());
        List<String> changedFiles = gitWorktreeService.listChangedFilesBetween(diffRoot, firstSha.value(), finalSha.value());
        String dossier = RetrospectiveMarkdownRenderer.buildDossier(request, changedFiles);
        String learnedDirRel = DevAgentConfigLoader.normalizeLearnedRulesDir(request.config().learnedRulesDir());
        String lessonsDirRel = DevAgentConfigLoader.normalizeLessonsDir(request.config().lessonsDir());
        String existingLearnedRules = artifactStore.readExistingLearnedRules(request.repoRoot(), learnedDirRel);

        AtomicReference<LlmTelemetryRecorder.TokenTelemetry> capturedTelemetry = new AtomicReference<>();
        PostMortemVerdict verdict = runPostMortemWithTelemetry(
            request.taskId(), diff, dossier, existingLearnedRules, capturedTelemetry
        );

        String safeTaskId = request.taskId().value();
        LlmTelemetryRecorder.TokenTelemetry telemetry = Objects.requireNonNullElseGet(
            capturedTelemetry.get(),
            () -> new LlmTelemetryRecorder.TokenTelemetry(DEFAULT_MODEL_NAME, 0, 0)
        );
        LessonRetrospective retro;
        try {
            String lessonMd = RetrospectiveMarkdownRenderer.renderLessonMarkdown(safeTaskId, verdict, dossier);
            Optional<String> lessonRelPath = artifactStore.writeLessonMarkdown(
                request.repoRoot(), lessonsDirRel, safeTaskId, lessonMd
            );
            String sanitizedSlug = persistProposedRuleIfApplicable(request, verdict, learnedDirRel);
            retro = buildRetrospective(
                request, commits, verdict, changedFiles, sanitizedSlug, lessonRelPath.orElse(""), now
            );
        } catch (RuntimeException artifactEx) {
            if (nonNull(uiEvents) && nonNull(capturedTelemetry.get())) {
                try {
                    LlmTelemetryRecorder.emitCostEvent(
                        request.taskId(), CognitivePhase.RETROSPECTIVE, DEFAULT_MODEL_NAME, telemetry, uiEvents
                    );
                } catch (BudgetExceededException budgetEx) {
                    budgetEx.addSuppressed(artifactEx);
                    throw budgetEx;
                } catch (RuntimeException emissionEx) {
                    artifactEx.addSuppressed(emissionEx);
                }
            }
            throw artifactEx;
        }
        return buildCompletedOutcome(retro, telemetry);
    }

    private PostMortemVerdict runPostMortemWithTelemetry(
        TaskId taskId,
        String diff,
        String dossier,
        String existingLearnedRules,
        AtomicReference<LlmTelemetryRecorder.TokenTelemetry> capturedTelemetry
    ) {
        AtomicBoolean failed = new AtomicBoolean(false);
        return LlmTelemetryRecorder.captureAround(
            telemetryOpt -> {
                if (telemetryOpt.isPresent()) {
                    LlmTelemetryRecorder.TokenTelemetry telemetry = telemetryOpt.get();
                    capturedTelemetry.set(telemetry);
                    if (failed.get() && nonNull(uiEvents)) {
                        LlmTelemetryRecorder.emitCostEvent(
                            taskId, CognitivePhase.RETROSPECTIVE, DEFAULT_MODEL_NAME, telemetry, uiEvents
                        );
                    }
                }
            },
            () -> {
                try {
                    return Objects.requireNonNullElseGet(
                        architectGatekeeper.conductPostMortem(diff, dossier, existingLearnedRules),
                        () -> fallbackVerdict(taskId, dossier)
                    );
                } catch (RuntimeException ex) {
                    failed.set(true);
                    throw ex;
                }
            }
        );
    }

    private static String defaultIfBlank(String candidate, String fallback) {
        if (candidate.isBlank()) {
            return fallback;
        }
        return candidate;
    }

    private static PostMortemVerdict fallbackVerdict(TaskId taskId, String dossier) {
        return PostMortemVerdict.builder()
            .generalizable(false)
            .rootCauseCategory("UNKNOWN")
            .ruleOutcome(RuleOutcome.NO_RULE)
            .lessonTitle("Retrospective for " + taskId.value())
            .lessonMarkdown(dossier)
            .build();
    }

    private record CommitSpan(CommitSha firstSha, CommitSha initialPrSha, CommitSha finalSha) {
    }

    private static LessonRetrospective buildRetrospective(
        DistillationRequest request,
        CommitSpan commits,
        PostMortemVerdict verdict,
        List<String> changedFiles,
        String sanitizedSlug,
        String lessonRelPath,
        Instant now
    ) {
        return LessonRetrospective.builder()
            .projectId(request.projectId())
            .taskRunId(request.taskRunId())
            .taskId(request.taskId())
            .prNumber(request.prNumber())
            .firstCandidateSha(commits.firstSha())
            .initialPrSha(commits.initialPrSha())
            .finalCommitSha(commits.finalSha())
            .internalReviewTurns(request.internalReviewTurns())
            .remoteRemediationTurns(request.remoteRemediationTurns())
            .generalizable(verdict.generalizable())
            .rootCauseCategory(verdict.rootCauseCategory())
            .triggerSource(String.join(",", request.triggerSources()))
            .affectedPaths(String.join(",", changedFiles))
            .ruleOutcome(resolveEffectiveRuleOutcome(verdict))
            .targetRuleSlug(sanitizedSlug)
            .lessonMarkdownPath(lessonRelPath)
            .bm25RetrievalCount(0)
            .createdAt(now)
            .build();
    }

    private static DistillationOutcome buildSkippedOutcome(
        DistillationRequest request,
        CommitSpan commits,
        Instant now
    ) {
        return DistillationOutcome.builder()
            .llmInvoked(false)
            .retrospective(LessonRetrospective.builder()
                .projectId(request.projectId())
                .taskRunId(request.taskRunId())
                .taskId(request.taskId())
                .prNumber(request.prNumber())
                .firstCandidateSha(commits.firstSha())
                .initialPrSha(commits.initialPrSha())
                .finalCommitSha(commits.finalSha())
                .internalReviewTurns(request.internalReviewTurns())
                .remoteRemediationTurns(request.remoteRemediationTurns())
                .generalizable(false)
                .rootCauseCategory("NONE")
                .triggerSource(String.join(",", request.triggerSources()))
                .affectedPaths("")
                .ruleOutcome(RuleOutcome.NO_RULE)
                .bm25RetrievalCount(0)
                .createdAt(now)
                .build())
            .build();
    }

    private String persistProposedRuleIfApplicable(
        DistillationRequest request,
        PostMortemVerdict verdict,
        String learnedDirRel
    ) {
        RuleOutcome outcome = verdict.ruleOutcome();
        if (!verdict.generalizable()
            || (outcome != RuleOutcome.PROPOSED_NEW && outcome != RuleOutcome.AMENDED_EXISTING)) {
            return "";
        }
        String sanitizedSlug = RetrospectiveMarkdownRenderer.normalizeSlug(verdict.targetRuleSlug(), request.taskId().value());
        String markdown = RetrospectiveMarkdownRenderer.renderProposedLearnedRule(sanitizedSlug, request, verdict);
        artifactStore.writeProposedLearnedRule(request.repoRoot(), learnedDirRel, sanitizedSlug, markdown);
        return sanitizedSlug;
    }

    private static RuleOutcome resolveEffectiveRuleOutcome(PostMortemVerdict verdict) {
        RuleOutcome outcome = verdict.ruleOutcome();
        if (verdict.generalizable()
            && (outcome == RuleOutcome.PROPOSED_NEW || outcome == RuleOutcome.AMENDED_EXISTING)) {
            return outcome;
        }
        return RuleOutcome.NO_RULE;
    }

    private static DistillationOutcome buildCompletedOutcome(
        LessonRetrospective retro,
        LlmTelemetryRecorder.TokenTelemetry telemetry
    ) {
        String capturedModel = defaultIfBlank(telemetry.modelName(), DEFAULT_MODEL_NAME);
        return DistillationOutcome.builder()
            .llmInvoked(true)
            .retrospective(retro)
            .modelName(capturedModel)
            .promptTokens(telemetry.promptTokens())
            .completionTokens(telemetry.completionTokens())
            .costUsd(ModelCostEstimator.estimateUsd(capturedModel, telemetry.promptTokens(), telemetry.completionTokens()))
            .build();
    }

    static String normalizeSlug(String rawSlug, String taskId) {
        return RetrospectiveMarkdownRenderer.normalizeSlug(rawSlug, taskId);
    }

    static String sanitizeYamlScalar(String raw) {
        return RetrospectiveMarkdownRenderer.sanitizeYamlScalar(raw);
    }
}
