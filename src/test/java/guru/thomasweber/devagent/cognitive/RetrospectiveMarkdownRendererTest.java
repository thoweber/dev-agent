package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.model.TaskId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RetrospectiveMarkdownRendererTest {

    @Test
    @DisplayName("Given request with empty remediation notes - when buildDossier - then renders None recorded fallback")
    void givenEmptyNotes_whenBuildDossier_thenRendersFallback() {
        RetrospectiveDistillationService.DistillationRequest request = sampleRequest(List.of());

        String dossier = RetrospectiveMarkdownRenderer.buildDossier(request, List.of("src/Foo.java"));

        assertThat(dossier)
            .contains("Task ID: TASK-900")
            .contains("Affected paths: src/Foo.java")
            .contains("- None recorded");
    }

    @Test
    @DisplayName("Given blank verdict fields - when renderLessonMarkdown - then applies safe defaults and YAML escaping")
    void givenBlankVerdictFields_whenRenderLessonMarkdown_thenAppliesDefaults() {
        PostMortemVerdict verdict = PostMortemVerdict.builder()
            .generalizable(true)
            .rootCauseCategory("")
            .ruleOutcome(RuleOutcome.NO_RULE)
            .lessonTitle("")
            .lessonMarkdown("")
            .build();

        String md = RetrospectiveMarkdownRenderer.renderLessonMarkdown("TASK-900", verdict, "Fallback dossier");

        assertThat(md)
            .contains("task_id: \"TASK-900\"")
            .contains("root_cause_category: \"OTHER\"")
            .contains("# Retrospective TASK-900")
            .contains("Fallback dossier");
    }

    @Test
    @DisplayName("Given blank rule fields - when renderProposedLearnedRule - then falls back to slug and lesson markdown")
    void givenBlankRuleFields_whenRenderProposedLearnedRule_thenAppliesFallbacks() {
        RetrospectiveDistillationService.DistillationRequest request = sampleRequest(List.of("Note 1"));
        PostMortemVerdict verdict = PostMortemVerdict.builder()
            .generalizable(true)
            .rootCauseCategory("")
            .ruleOutcome(RuleOutcome.PROPOSED_NEW)
            .lessonMarkdown("Lesson body")
            .ruleTitle("")
            .ruleSummary("")
            .ruleBody("")
            .build();

        String ruleMd = RetrospectiveMarkdownRenderer.renderProposedLearnedRule("safe-slug", request, verdict);

        assertThat(ruleMd)
            .contains("id: \"LEARNED-safe-slug\"")
            .contains("# safe-slug")
            .contains("## Summary\nsafe-slug")
            .contains("## Rule\nLesson body");
    }

    private static RetrospectiveDistillationService.DistillationRequest sampleRequest(List<String> notes) {
        return RetrospectiveDistillationService.DistillationRequest.builder()
            .repoRoot(Path.of("."))
            .worktreePath(Path.of("."))
            .projectId(ProjectId.fromCoordinate("proj-1"))
            .taskRunId(1L)
            .taskId(TaskId.of("TASK-900"))
            .prNumber(10)
            .firstCandidateSha(CommitSha.of("sha1"))
            .initialPrSha(CommitSha.of("sha2"))
            .finalCommitSha(CommitSha.of("sha3"))
            .internalReviewTurns(1)
            .remoteRemediationTurns(2)
            .triggerSources(List.of("REMOTE_CI"))
            .remediationNotes(notes)
            .config(null)
            .build();
    }
}
