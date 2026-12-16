package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.RetrospectiveArtifactStore;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Executes the unified pre-push + post-push retrospective learning pipeline (ADR-017):
 * enforces the $0.00 clean-run fast skip, writes Markdown lessons to {@code .agents/lessons/},
 * and emits deduplicated {@code status: proposed} candidate rules to {@code .agents/rules/learned/}.
 */
@ApplicationScoped
@RegisterForReflection
public class RetrospectiveDistillationService {

    private static final String DEFAULT_ROOT_CAUSE = "OTHER";
    private static final Pattern NON_SLUG_CHARS = Pattern.compile("[^a-z0-9]+");
    private static final int MAX_SLUG_LENGTH = 64;

    private final ArchitectGatekeeper architectGatekeeper;
    private final GitWorktreeService gitWorktreeService;
    private final RetrospectiveArtifactStore artifactStore;

    @Inject
    public RetrospectiveDistillationService(
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService,
        RetrospectiveArtifactStore artifactStore
    ) {
        this.architectGatekeeper = architectGatekeeper;
        this.gitWorktreeService = Objects.requireNonNullElseGet(gitWorktreeService, GitWorktreeService::new);
        this.artifactStore = Objects.requireNonNullElseGet(artifactStore, RetrospectiveArtifactStore::new);
    }

    public RetrospectiveDistillationService(
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService
    ) {
        this(architectGatekeeper, gitWorktreeService, new RetrospectiveArtifactStore());
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record DistillationRequest(
        Path repoRoot,
        Path worktreePath,
        String projectId,
        Long taskRunId,
        String taskId,
        Integer prNumber,
        String firstCandidateSha,
        String initialPrSha,
        String finalCommitSha,
        int internalReviewTurns,
        int remoteRemediationTurns,
        List<String> triggerSources,
        List<String> remediationNotes,
        DevAgentConfig.LearningConfig config
    ) {
        public DistillationRequest {
            triggerSources = List.copyOf(Objects.requireNonNullElse(triggerSources, List.of()));
            remediationNotes = List.copyOf(Objects.requireNonNullElse(remediationNotes, List.of()));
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
            retrospective = Objects.requireNonNullElseGet(retrospective, () -> LessonRetrospective.builder().build());
            if (isNull(modelName) || modelName.isBlank()) {
                modelName = "architect-gate";
            }
            costUsd = Objects.requireNonNullElse(costUsd, BigDecimal.ZERO);
        }
    }

    public DistillationOutcome distill(DistillationRequest request) {
        DevAgentConfigLoader.validateWorkspaceLearningPolicy(request.config());
        Instant now = Instant.now();
        String firstSha = Objects.requireNonNullElse(request.firstCandidateSha(), "");
        if (firstSha.isBlank()) {
            firstSha = "HEAD";
        }
        String initialPrSha = Objects.requireNonNullElse(request.initialPrSha(), "");
        if (initialPrSha.isBlank()) {
            initialPrSha = firstSha;
        }
        String finalSha = Objects.requireNonNullElse(request.finalCommitSha(), "");
        if (finalSha.isBlank()) {
            finalSha = initialPrSha;
        }
        boolean cleanRunSkipEnabled = isNull(request.config()) || request.config().cleanRunFastSkip();
        boolean learningEnabled = isNull(request.config()) || request.config().enabled();

        boolean zeroTurns = request.internalReviewTurns() == 0 && request.remoteRemediationTurns() == 0;
        if (!learningEnabled || (cleanRunSkipEnabled && (zeroTurns || firstSha.equals(finalSha)))) {
            return buildSkippedOutcome(request, firstSha, initialPrSha, finalSha, now);
        }

        Path diffRoot = Objects.requireNonNullElse(request.worktreePath(), request.repoRoot());
        String diff = gitWorktreeService.computeDiffBetween(diffRoot, firstSha, finalSha);
        List<String> changedFiles = gitWorktreeService.listChangedFilesBetween(diffRoot, firstSha, finalSha);
        String dossier = buildDossier(request, changedFiles);
        String learnedDirRel = resolveLearnedRulesDir(request.config());
        String lessonsDirRel = resolveLessonsDir(request.config());
        String existingLearnedRules = "";
        if (nonNull(request.repoRoot())) {
            existingLearnedRules = artifactStore.readExistingLearnedRules(request.repoRoot(), learnedDirRel);
        }

        LlmTelemetryRecorder.startCapture();
        PostMortemVerdict verdict;
        Optional<LlmTelemetryRecorder.TokenTelemetry> telemetryOpt;
        try {
            verdict = Objects.requireNonNullElseGet(
                architectGatekeeper.conductPostMortem(diff, dossier, existingLearnedRules),
                () -> PostMortemVerdict.builder()
                    .generalizable(false)
                    .rootCauseCategory("UNKNOWN")
                    .ruleOutcome(RuleOutcome.NO_RULE)
                    .lessonTitle("Retrospective for " + request.taskId())
                    .lessonMarkdown(dossier)
                    .build()
            );
            telemetryOpt = LlmTelemetryRecorder.consumeCapture();
        } finally {
            LlmTelemetryRecorder.clear();
        }

        Optional<String> lessonRelPath = Optional.empty();
        if (nonNull(request.repoRoot())) {
            lessonRelPath = writeLessonMarkdown(request.repoRoot(), lessonsDirRel, request.taskId(), verdict, dossier);
        }
        String sanitizedSlug = persistProposedRuleIfApplicable(request, verdict, learnedDirRel);
        RuleOutcome effectiveOutcome = resolveEffectiveRuleOutcome(verdict);

        LessonRetrospective retro = LessonRetrospective.builder()
            .projectId(request.projectId())
            .taskRunId(request.taskRunId())
            .taskId(request.taskId())
            .prNumber(request.prNumber())
            .firstCandidateSha(firstSha)
            .initialPrSha(initialPrSha)
            .finalCommitSha(finalSha)
            .internalReviewTurns(request.internalReviewTurns())
            .remoteRemediationTurns(request.remoteRemediationTurns())
            .generalizable(verdict.generalizable())
            .rootCauseCategory(Objects.requireNonNullElse(verdict.rootCauseCategory(), DEFAULT_ROOT_CAUSE))
            .triggerSource(String.join(",", request.triggerSources()))
            .affectedPaths(String.join(",", changedFiles))
            .ruleOutcome(effectiveOutcome)
            .targetRuleSlug(sanitizedSlug)
            .lessonMarkdownPath(lessonRelPath.orElse(""))
            .bm25RetrievalCount(0)
            .createdAt(now)
            .build();

        LlmTelemetryRecorder.TokenTelemetry telemetry = telemetryOpt.orElse(
            new LlmTelemetryRecorder.TokenTelemetry("architect-gate", 0, 0)
        );
        return buildCompletedOutcome(retro, telemetry);
    }

    private static DistillationOutcome buildSkippedOutcome(
        DistillationRequest request,
        String firstSha,
        String initialPrSha,
        String finalSha,
        Instant now
    ) {
        return DistillationOutcome.builder()
            .llmInvoked(false)
            .retrospective(LessonRetrospective.builder()
                .projectId(request.projectId())
                .taskRunId(request.taskRunId())
                .taskId(request.taskId())
                .prNumber(request.prNumber())
                .firstCandidateSha(firstSha)
                .initialPrSha(initialPrSha)
                .finalCommitSha(finalSha)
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
        String sanitizedSlug = normalizeSlug(verdict.targetRuleSlug(), request.taskId());
        if (nonNull(request.repoRoot())) {
            writeProposedLearnedRule(request.repoRoot(), learnedDirRel, sanitizedSlug, request, verdict);
        }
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
        String capturedModel = "architect-gate";
        if (!telemetry.modelName().isBlank()) {
            capturedModel = telemetry.modelName();
        }

        return DistillationOutcome.builder()
            .llmInvoked(true)
            .retrospective(retro)
            .modelName(capturedModel)
            .promptTokens(telemetry.promptTokens())
            .completionTokens(telemetry.completionTokens())
            .costUsd(BigDecimal.ZERO)
            .build();
    }

    private Optional<String> writeLessonMarkdown(
        Path repoRoot,
        String lessonsDirRel,
        String taskId,
        PostMortemVerdict verdict,
        String dossier
    ) {
        String safeTaskId = TaskId.of(taskId).value();
        String rawTitle = verdict.lessonTitle();
        if (rawTitle.isBlank()) {
            rawTitle = "Retrospective " + safeTaskId;
        }
        String title = sanitizeSingleLineHeading(rawTitle);
        String body = verdict.lessonMarkdown();
        if (body.isBlank()) {
            body = dossier;
        }
        String rootCause = verdict.rootCauseCategory();
        if (rootCause.isBlank()) {
            rootCause = DEFAULT_ROOT_CAUSE;
        }
        String markdown = """
            ---
            task_id: "%s"
            root_cause_category: "%s"
            rule_outcome: "%s"
            generalizable: %s
            ---

            # %s

            %s
            """.formatted(
            sanitizeYamlScalar(safeTaskId),
            sanitizeYamlScalar(rootCause),
            sanitizeYamlScalar(verdict.ruleOutcome().name()),
            verdict.generalizable(),
            title,
            body
        );
        return artifactStore.writeLessonMarkdown(repoRoot, lessonsDirRel, safeTaskId, markdown);
    }

    private void writeProposedLearnedRule(
        Path repoRoot,
        String learnedDirRel,
        String slug,
        DistillationRequest request,
        PostMortemVerdict verdict
    ) {
        String rawTitle = verdict.ruleTitle();
        if (rawTitle.isBlank()) {
            rawTitle = slug;
        }
        String headingTitle = sanitizeSingleLineHeading(rawTitle);
        String summary = verdict.ruleSummary();
        if (summary.isBlank()) {
            summary = headingTitle;
        }
        String body = verdict.ruleBody();
        if (body.isBlank()) {
            body = verdict.lessonMarkdown();
        }
        String rootCause = verdict.rootCauseCategory();
        if (rootCause.isBlank()) {
            rootCause = DEFAULT_ROOT_CAUSE;
        }
        String markdown = """
            ---
            status: proposed
            id: "LEARNED-%s"
            title: "%s"
            source_task: "%s"
            root_cause_category: "%s"
            trigger_source: "%s"
            ---

            # %s

            ## Summary
            %s

            ## Rule
            %s
            """.formatted(
            sanitizeYamlScalar(slug),
            sanitizeYamlScalar(rawTitle),
            sanitizeYamlScalar(TaskId.of(request.taskId()).value()),
            sanitizeYamlScalar(rootCause),
            sanitizeYamlScalar(String.join(",", request.triggerSources())),
            headingTitle,
            summary,
            body
        );
        artifactStore.writeProposedLearnedRule(repoRoot, learnedDirRel, slug, markdown);
    }

    private static String buildDossier(DistillationRequest request, List<String> changedFiles) {
        String notesBlock = "- None recorded";
        if (!request.remediationNotes().isEmpty()) {
            notesBlock = "- " + String.join("\n- ", request.remediationNotes());
        }
        return """
            Task ID: %s
            Internal review turns: %d
            Remote remediation turns: %d
            Trigger sources: %s
            Affected paths: %s
            Remediation notes:
            %s
            """.formatted(
            request.taskId(),
            request.internalReviewTurns(),
            request.remoteRemediationTurns(),
            String.join(", ", request.triggerSources()),
            String.join(", ", changedFiles),
            notesBlock
        );
    }

    static String normalizeSlug(String rawSlug, String taskId) {
        String candidate = "lesson-" + taskId;
        if (!rawSlug.isBlank()) {
            candidate = rawSlug;
        }
        String stripped = candidate.trim().toLowerCase(Locale.ROOT);
        String slug = NON_SLUG_CHARS.matcher(stripped).replaceAll("-");
        while (slug.startsWith("-")) {
            slug = slug.substring(1);
        }
        while (slug.endsWith("-")) {
            slug = slug.substring(0, slug.length() - 1);
        }
        if (slug.isEmpty()) {
            slug = "lesson-" + TaskId.of(taskId).value().toLowerCase(Locale.ROOT);
        }
        if (slug.length() > MAX_SLUG_LENGTH) {
            slug = slug.substring(0, MAX_SLUG_LENGTH);
        }
        return slug;
    }

    private static String resolveLessonsDir(DevAgentConfig.LearningConfig config) {
        return DevAgentConfigLoader.normalizeLessonsDir(config.lessonsDir());
    }

    private static String resolveLearnedRulesDir(DevAgentConfig.LearningConfig config) {
        return DevAgentConfigLoader.normalizeLearnedRulesDir(config.learnedRulesDir());
    }

    static String sanitizeYamlScalar(String raw) {
        Objects.requireNonNull(raw, "raw must not be null");
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t' || ch < 0x20 || ch == 0x7F) {
                sb.append(' ');
            } else if (ch == '\\') {
                sb.append("\\\\");
            } else if (ch == '"') {
                sb.append("\\\"");
            } else {
                sb.append(ch);
            }
        }
        return sb.toString().replace("---", "-").trim();
    }

    private static String sanitizeSingleLineHeading(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t' || ch < 0x20 || ch == 0x7F) {
                sb.append(' ');
            } else {
                sb.append(ch);
            }
        }
        return sb.toString().replace("---", "-").trim();
    }
}
