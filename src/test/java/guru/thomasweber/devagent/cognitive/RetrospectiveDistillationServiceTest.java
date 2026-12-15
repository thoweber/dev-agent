package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.LessonRetrospective;
import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.testutil.PostMortemVerdictMother;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RetrospectiveDistillationServiceTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given clean run with 0 internal and 0 remote turns - when distill called - then skips conductPostMortem at $0.00")
    void givenCleanRun_whenDistill_thenSkipsPostMortemAtZeroCost() {
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        RetrospectiveDistillationService service = new RetrospectiveDistillationService(gatekeeper, gitService);

        DevAgentConfig config = configLoader.loadFromYaml("");
        RetrospectiveDistillationService.DistillationRequest request = RetrospectiveDistillationService.DistillationRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .projectId("proj-1")
            .taskRunId(1L)
            .taskId("TASK-CLEAN")
            .firstCandidateSha("aaaa")
            .initialPrSha("aaaa")
            .finalCommitSha("aaaa")
            .internalReviewTurns(0)
            .remoteRemediationTurns(0)
            .triggerSources(List.of())
            .remediationNotes(List.of())
            .config(config.learning())
            .build();

        RetrospectiveDistillationService.DistillationOutcome outcome = service.distill(request);

        assertThat(outcome.llmInvoked()).isFalse();
        assertThat(outcome.retrospective().ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);
        assertThat(outcome.retrospective().generalizable()).isFalse();
        verifyNoInteractions(gatekeeper);
    }

    @Test
    @DisplayName("Given remediation turns - when distill returns PROPOSED_NEW - then writes lesson and proposed learned rule")
    void givenRemediationTurns_whenProposedNew_thenWritesLessonAndProposedRule() throws IOException {
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        when(gitService.computeDiffBetween(tempDir, "sha-1", "sha-2"))
            .thenReturn("+ @Blocking\n+ public void save() {}");
        when(gitService.listChangedFilesBetween(tempDir, "sha-1", "sha-2"))
            .thenReturn(List.of("src/main/java/OrderResource.java"));

        PostMortemVerdict verdict = PostMortemVerdictMother.proposedNew();
        when(gatekeeper.conductPostMortem(anyString(), anyString(), anyString())).thenReturn(verdict);

        RetrospectiveDistillationService service = new RetrospectiveDistillationService(gatekeeper, gitService);
        DevAgentConfig config = configLoader.loadFromYaml("");

        RetrospectiveDistillationService.DistillationOutcome outcome = service.distill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(tempDir)
                .worktreePath(tempDir)
                .projectId("proj-1")
                .taskRunId(2L)
                .taskId("TASK-502")
                .prNumber(99)
                .firstCandidateSha("sha-1")
                .initialPrSha("sha-1b")
                .finalCommitSha("sha-2")
                .internalReviewTurns(1)
                .remoteRemediationTurns(1)
                .triggerSources(List.of("ARCHITECT_GATE", "REMOTE_CI"))
                .remediationNotes(List.of("Added @Blocking"))
                .config(config.learning())
                .build()
        );

        assertThat(outcome.llmInvoked()).isTrue();
        LessonRetrospective retro = outcome.retrospective();
        assertThat(retro.ruleOutcome()).isEqualTo(RuleOutcome.PROPOSED_NEW);
        assertThat(retro.targetRuleSlug()).isEqualTo("blocking-panache-handler");
        assertThat(retro.lessonMarkdownPath()).isEqualTo(".agents/lessons/TASK-502.md");

        Path lessonFile = tempDir.resolve(".agents/lessons/TASK-502.md");
        Path ruleFile = tempDir.resolve(".agents/rules/learned/blocking-panache-handler.md");
        assertThat(lessonFile).exists();
        assertThat(Files.readString(lessonFile)).contains("TASK-502").contains("@Blocking");
        assertThat(ruleFile).exists();
        assertThat(Files.readString(ruleFile)).contains("status: proposed").contains("LEARNED-blocking-panache-handler");
        verify(gatekeeper).conductPostMortem(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Given NO_RULE or unsafe slug on AMENDED_EXISTING - when distill runs - then skips rule write or normalizes slug safely")
    void givenNoRuleOrAmendedExisting_whenDistill_thenProtectsFilesystemAndDeduplicates() throws IOException {
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        when(gitService.computeDiffBetween(tempDir, "sha-1", "sha-2")).thenReturn("+ fix");
        when(gitService.listChangedFilesBetween(tempDir, "sha-1", "sha-2")).thenReturn(List.of("App.java"));

        when(gatekeeper.conductPostMortem(anyString(), anyString(), anyString()))
            .thenReturn(PostMortemVerdictMother.noRule())
            .thenReturn(PostMortemVerdictMother.builder()
                .ruleOutcome(RuleOutcome.AMENDED_EXISTING)
                .targetRuleSlug("../Escape Slug!")
                .build());

        RetrospectiveDistillationService service = new RetrospectiveDistillationService(gatekeeper, gitService);
        DevAgentConfig config = configLoader.loadFromYaml("");

        RetrospectiveDistillationService.DistillationRequest baseReq = RetrospectiveDistillationService.DistillationRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .projectId("proj-1")
            .taskRunId(3L)
            .taskId("TASK-503")
            .firstCandidateSha("sha-1")
            .initialPrSha("sha-1")
            .finalCommitSha("sha-2")
            .internalReviewTurns(1)
            .remoteRemediationTurns(0)
            .triggerSources(List.of("ARCHITECT_GATE"))
            .remediationNotes(List.of("Fixed typo"))
            .config(config.learning())
            .build();

        RetrospectiveDistillationService.DistillationOutcome noRuleOutcome = service.distill(baseReq);
        assertThat(noRuleOutcome.retrospective().ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);
        assertThat(tempDir.resolve(".agents/rules/learned")).doesNotExist();

        RetrospectiveDistillationService.DistillationOutcome amendedOutcome = service.distill(
            baseReq.toBuilder().taskId("TASK-504").build()
        );
        assertThat(amendedOutcome.retrospective().ruleOutcome()).isEqualTo(RuleOutcome.AMENDED_EXISTING);
        assertThat(amendedOutcome.retrospective().targetRuleSlug()).isEqualTo("escape-slug");
        Path amendedFile = tempDir.resolve(".agents/rules/learned/escape-slug.md");
        assertThat(amendedFile).exists();
        assertThat(Files.readString(amendedFile)).contains("status: proposed");
    }

    @Test
    @DisplayName("Given disabled learning, existing learned rules, null verdict, and slug edge cases - when distill runs - then handles safely")
    void givenEdgeCases_whenDistillRuns_thenHandlesSafely() throws IOException {
        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        GitWorktreeService gitService = mock(GitWorktreeService.class);
        RetrospectiveDistillationService service = new RetrospectiveDistillationService(gatekeeper, gitService);

        DevAgentConfig disabled = configLoader.loadFromYaml("""
            agent:
              learning:
                enabled: false
            """);
        RetrospectiveDistillationService.DistillationOutcome disabledOutcome = service.distill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(tempDir)
                .projectId("proj-1")
                .taskId("TASK-OFF")
                .internalReviewTurns(2)
                .config(disabled.learning())
                .build()
        );
        assertThat(disabledOutcome.llmInvoked()).isFalse();

        // Seed existing .agents/rules/learned/ file + non-md file, and return null verdict
        Path learnedDir = Files.createDirectories(tempDir.resolve(".agents/rules/learned"));
        Files.writeString(learnedDir.resolve("existing-rule.md"), "# Existing\n");
        Files.writeString(learnedDir.resolve("notes.txt"), "ignore");
        when(gitService.computeDiffBetween(tempDir, "sha-1", "sha-2")).thenReturn("+ fix");
        when(gitService.listChangedFilesBetween(tempDir, "sha-1", "sha-2")).thenReturn(List.of("App.java"));
        when(gatekeeper.conductPostMortem(anyString(), anyString(), anyString())).thenReturn(null);

        RetrospectiveDistillationService.DistillationOutcome nullVerdictOutcome = service.distill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(tempDir)
                .worktreePath(tempDir)
                .projectId("proj-1")
                .taskRunId(4L)
                .taskId("TASK-NULL-VERDICT")
                .firstCandidateSha("sha-1")
                .initialPrSha("sha-1")
                .finalCommitSha("sha-2")
                .internalReviewTurns(1)
                .remediationNotes(List.of("Fixed"))
                .config(configLoader.loadFromYaml("").learning())
                .build()
        );
        assertThat(nullVerdictOutcome.llmInvoked()).isTrue();
        assertThat(nullVerdictOutcome.retrospective().ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);

        assertThat(RetrospectiveDistillationService.normalizeSlug("---", "TASK-9")).isEqualTo("lesson-task-9");
        assertThat(RetrospectiveDistillationService.normalizeSlug("a".repeat(100), "TASK-9")).hasSize(64);

        // Custom learnedRulesDir/lessonsDir with trailing slash + cleanRunFastSkip disabled
        DevAgentConfig customDirsConfig = configLoader.loadFromYaml("""
            agent:
              learning:
                clean-run-fast-skip: false
                lessons-dir: .agents/custom-lessons/
                learned-rules-dir: .agents/custom-learned/
            """);
        RetrospectiveDistillationService.DistillationOutcome customOutcome = service.distill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(tempDir)
                .projectId("proj-1")
                .taskId("TASK-CUSTOM")
                .internalReviewTurns(0)
                .config(customDirsConfig.learning())
                .build()
        );
        assertThat(customOutcome.llmInvoked()).isTrue();
        assertThat(customOutcome.retrospective().lessonMarkdownPath()).isEqualTo(".agents/custom-lessons/TASK-CUSTOM.md");

        // Null config, remoteRemediationTurns > 0, empty learned dir, generalizable=false with PROPOSED_NEW, null/blank slugs, null repoRoot
        Path emptyLearnedDir = Files.createDirectories(tempDir.resolve(".agents/rules/learned-empty"));
        Files.deleteIfExists(emptyLearnedDir);
        Files.createDirectories(tempDir.resolve(".agents/rules/learned"));
        Files.writeString(tempDir.resolve(".agents/rules/learned/ignored.txt"), "skip");
        Files.deleteIfExists(tempDir.resolve(".agents/rules/learned/existing-rule.md"));

        when(gitService.computeDiffBetween(tempDir, "HEAD", "final-sha")).thenReturn("+ change");
        when(gitService.listChangedFilesBetween(tempDir, "HEAD", "final-sha")).thenReturn(List.of("File.java"));
        when(gatekeeper.conductPostMortem(anyString(), anyString(), anyString())).thenReturn(
            PostMortemVerdictMother.builder()
                .generalizable(false)
                .ruleOutcome(RuleOutcome.PROPOSED_NEW)
                .build()
        );
        RetrospectiveDistillationService.DistillationOutcome remoteTurnNullConfig = service.distill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(tempDir)
                .worktreePath(tempDir)
                .projectId("proj-1")
                .taskId("TASK-REMOTE-ONLY")
                .finalCommitSha("final-sha")
                .internalReviewTurns(0)
                .remoteRemediationTurns(1)
                .config(null)
                .build()
        );
        assertThat(remoteTurnNullConfig.llmInvoked()).isTrue();
        assertThat(remoteTurnNullConfig.retrospective().targetRuleSlug()).isNull();

        RetrospectiveDistillationService.DistillationOutcome nullRepoOutcome = service.distill(
            RetrospectiveDistillationService.DistillationRequest.builder()
                .repoRoot(null)
                .worktreePath(tempDir)
                .projectId("proj-1")
                .taskId("TASK-NULL-REPO")
                .firstCandidateSha("sha1")
                .finalCommitSha("sha2")
                .internalReviewTurns(1)
                .config(customDirsConfig.learning())
                .build()
        );
        assertThat(nullRepoOutcome.retrospective().lessonMarkdownPath()).isNull();
        assertThat(RetrospectiveDistillationService.normalizeSlug(null, "TASK-10")).isEqualTo("lesson-task-10");
        assertThat(RetrospectiveDistillationService.normalizeSlug("   ", "TASK-10")).isEqualTo("lesson-task-10");
    }
}
