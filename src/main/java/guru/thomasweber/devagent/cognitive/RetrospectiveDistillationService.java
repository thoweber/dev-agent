package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.RepoPath;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.WorkspaceJailValidator;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Stream;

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

    private static final Logger LOG = Logger.getLogger(RetrospectiveDistillationService.class);
    private static final String DEFAULT_LESSONS_DIR = ".agents/lessons";
    private static final String DEFAULT_LEARNED_RULES_DIR = ".agents/rules/learned";
    private static final Pattern NON_SLUG_CHARS = Pattern.compile("[^a-z0-9]+");
    private static final int MAX_SLUG_LENGTH = 64;

    private final ArchitectGatekeeper architectGatekeeper;
    private final GitWorktreeService gitWorktreeService;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public RetrospectiveDistillationService(
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService,
        SecretRedactionFilter secretFilter
    ) {
        this.architectGatekeeper = architectGatekeeper;
        this.gitWorktreeService = Objects.requireNonNullElseGet(gitWorktreeService, GitWorktreeService::new);
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public RetrospectiveDistillationService(
        ArchitectGatekeeper architectGatekeeper,
        GitWorktreeService gitWorktreeService
    ) {
        this(architectGatekeeper, gitWorktreeService, new SecretRedactionFilter());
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
        LessonRetrospective retrospective
    ) {
    }

    public DistillationOutcome distill(DistillationRequest request) {
        Instant now = Instant.now();
        String firstSha = Objects.requireNonNullElse(request.firstCandidateSha(), "HEAD");
        String initialPrSha = Objects.requireNonNullElse(request.initialPrSha(), firstSha);
        String finalSha = Objects.requireNonNullElse(request.finalCommitSha(), initialPrSha);
        boolean cleanRunSkipEnabled = isNull(request.config()) || request.config().cleanRunFastSkip();
        boolean learningEnabled = isNull(request.config()) || request.config().enabled();

        boolean zeroTurns = request.internalReviewTurns() == 0 && request.remoteRemediationTurns() == 0;
        if (!learningEnabled || (cleanRunSkipEnabled && (zeroTurns || firstSha.equals(finalSha)))) {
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

        Path diffRoot = nonNull(request.worktreePath()) ? request.worktreePath() : request.repoRoot();
        String diff = gitWorktreeService.computeDiffBetween(diffRoot, firstSha, finalSha);
        List<String> changedFiles = gitWorktreeService.listChangedFilesBetween(diffRoot, firstSha, finalSha);
        String dossier = buildDossier(request, changedFiles);
        String learnedDirRel = resolveLearnedRulesDir(request.config());
        String lessonsDirRel = resolveLessonsDir(request.config());
        String existingLearnedRules = readExistingLearnedRules(request.repoRoot(), learnedDirRel);

        PostMortemVerdict verdict = Objects.requireNonNullElseGet(
            architectGatekeeper.conductPostMortem(diff, dossier, existingLearnedRules),
            () -> PostMortemVerdict.builder()
                .generalizable(false)
                .rootCauseCategory("UNKNOWN")
                .ruleOutcome(RuleOutcome.NO_RULE)
                .lessonTitle("Retrospective for " + request.taskId())
                .lessonMarkdown(dossier)
                .build()
        );

        String lessonRelPath = writeLessonMarkdown(request.repoRoot(), lessonsDirRel, request.taskId(), verdict, dossier);
        RuleOutcome effectiveOutcome = normalizeRuleOutcome(verdict);
        String sanitizedSlug = null;
        if (verdict.generalizable()
            && (effectiveOutcome == RuleOutcome.PROPOSED_NEW || effectiveOutcome == RuleOutcome.AMENDED_EXISTING)) {
            sanitizedSlug = normalizeSlug(verdict.targetRuleSlug(), request.taskId());
            writeProposedLearnedRule(request.repoRoot(), learnedDirRel, sanitizedSlug, request, verdict);
        } else {
            effectiveOutcome = RuleOutcome.NO_RULE;
        }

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
            .rootCauseCategory(Objects.requireNonNullElse(verdict.rootCauseCategory(), "OTHER"))
            .triggerSource(String.join(",", request.triggerSources()))
            .affectedPaths(String.join(",", changedFiles))
            .ruleOutcome(effectiveOutcome)
            .targetRuleSlug(sanitizedSlug)
            .lessonMarkdownPath(lessonRelPath)
            .bm25RetrievalCount(0)
            .createdAt(now)
            .build();

        return DistillationOutcome.builder()
            .llmInvoked(true)
            .retrospective(retro)
            .build();
    }

    private String writeLessonMarkdown(
        Path repoRoot,
        String lessonsDirRel,
        String taskId,
        PostMortemVerdict verdict,
        String dossier
    ) {
        if (isNull(repoRoot)) {
            return null;
        }
        String safeTaskId = TaskId.of(taskId).value();
        String relPath = lessonsDirRel + "/" + safeTaskId + ".md";
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            RepoPath target = jail.validateForWrite(relPath);
            Files.createDirectories(target.toPath().getParent());
            String title = Objects.requireNonNullElse(verdict.lessonTitle(), "Retrospective " + safeTaskId);
            String body = Objects.requireNonNullElse(verdict.lessonMarkdown(), dossier);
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
                safeTaskId,
                Objects.requireNonNullElse(verdict.rootCauseCategory(), "OTHER"),
                normalizeRuleOutcome(verdict).name(),
                verdict.generalizable(),
                title,
                body
            );
            PathGuard.writeOwnerOnlyAtomically(target.toPath(), secretFilter.sanitize(markdown).value());
            return relPath;
        } catch (IOException e) {
            LOG.warnf(e, "Failed to write retrospective lesson file for %s: %s", safeTaskId, e.getMessage());
            return null;
        }
    }

    private void writeProposedLearnedRule(
        Path repoRoot,
        String learnedDirRel,
        String slug,
        DistillationRequest request,
        PostMortemVerdict verdict
    ) {
        if (isNull(repoRoot) || isNull(slug)) {
            return;
        }
        String relPath = learnedDirRel + "/" + slug + ".md";
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            RepoPath target = jail.validateForWrite(relPath);
            Files.createDirectories(target.toPath().getParent());
            String title = Objects.requireNonNullElse(verdict.ruleTitle(), slug);
            String summary = Objects.requireNonNullElse(verdict.ruleSummary(), title);
            String body = Objects.requireNonNullElse(verdict.ruleBody(), Objects.requireNonNullElse(verdict.lessonMarkdown(), ""));
            String markdown = """
                ---
                id: "LEARNED-%s"
                title: "%s"
                status: proposed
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
                slug,
                title.replace("\"", "'"),
                TaskId.of(request.taskId()).value(),
                Objects.requireNonNullElse(verdict.rootCauseCategory(), "OTHER"),
                String.join(",", request.triggerSources()),
                title,
                summary,
                body
            );
            PathGuard.writeOwnerOnlyAtomically(target.toPath(), secretFilter.sanitize(markdown).value());
        } catch (IOException e) {
            LOG.warnf(e, "Failed to write proposed learned rule %s: %s", slug, e.getMessage());
        }
    }

    private String readExistingLearnedRules(Path repoRoot, String learnedDirRel) {
        if (isNull(repoRoot)) {
            return "";
        }
        try {
            WorkspaceJailValidator jail = new WorkspaceJailValidator(repoRoot);
            Path learnedDir = jail.validateAndResolve(learnedDirRel);
            if (!Files.isDirectory(learnedDir, LinkOption.NOFOLLOW_LINKS)) {
                return "No existing learned rules.";
            }
            StringBuilder sb = new StringBuilder();
            try (Stream<Path> files = Files.list(learnedDir)) {
                List<Path> sorted = files
                    .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && p.getFileName().toString().endsWith(".md"))
                    .sorted()
                    .limit(20)
                    .toList();
                for (Path file : sorted) {
                    sb.append("## ").append(file.getFileName()).append('\n');
                    sb.append(PathGuard.readRegularFileBounded(file, 4096)).append('\n');
                }
            }
            return sb.isEmpty() ? "No existing learned rules." : secretFilter.sanitize(sb.toString()).value();
        } catch (IOException | SecurityException _) {
            return "No existing learned rules.";
        }
    }

    private static String buildDossier(DistillationRequest request, List<String> changedFiles) {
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
            request.remediationNotes().isEmpty() ? "- None recorded" : "- " + String.join("\n- ", request.remediationNotes())
        );
    }

    private static RuleOutcome normalizeRuleOutcome(PostMortemVerdict verdict) {
        if (isNull(verdict) || isNull(verdict.ruleOutcome())) {
            return RuleOutcome.NO_RULE;
        }
        return verdict.ruleOutcome();
    }

    static String normalizeSlug(String rawSlug, String taskId) {
        String candidate = nonNull(rawSlug) && !rawSlug.isBlank() ? rawSlug : "lesson-" + taskId;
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
        if (nonNull(config) && nonNull(config.lessonsDir()) && !config.lessonsDir().isBlank()) {
            return trimTrailingSlash(config.lessonsDir().trim());
        }
        return DEFAULT_LESSONS_DIR;
    }

    private static String resolveLearnedRulesDir(DevAgentConfig.LearningConfig config) {
        if (nonNull(config) && nonNull(config.learnedRulesDir()) && !config.learnedRulesDir().isBlank()) {
            return trimTrailingSlash(config.learnedRulesDir().trim());
        }
        return DEFAULT_LEARNED_RULES_DIR;
    }

    private static String trimTrailingSlash(String path) {
        String result = path.replace('\\', '/');
        while (result.endsWith("/") && result.length() > 1) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }
}
