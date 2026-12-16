package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.TaskId;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Renders YAML-frontmatter Markdown lessons and proposed learned rules for {@link RetrospectiveDistillationService}.
 */
final class RetrospectiveMarkdownRenderer {

    private static final String DEFAULT_ROOT_CAUSE = "OTHER";
    private static final Pattern NON_SLUG_CHARS = Pattern.compile("[^a-z0-9]+");
    private static final int MAX_SLUG_LENGTH = 64;

    private RetrospectiveMarkdownRenderer() {}

    static String buildDossier(
        RetrospectiveDistillationService.DistillationRequest request,
        List<String> changedFiles
    ) {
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

    static String renderLessonMarkdown(String safeTaskId, PostMortemVerdict verdict, String dossier) {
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
        return """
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
    }

    static String renderProposedLearnedRule(
        String slug,
        RetrospectiveDistillationService.DistillationRequest request,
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
        return """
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

    static String sanitizeYamlScalar(String raw) {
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
