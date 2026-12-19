package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;


import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LearningAndCognitiveModelsTest {

    @Test
    @DisplayName("Given ImplementationPlan and CognitiveExecutionResult - when built with mutable lists - then copy defensively")
    void givenPlanAndResult_whenBuilt_thenDefensiveCopyLists() {
        List<String> phases = new ArrayList<>(List.of("1. Write failing test", "2. Implement service"));
        List<String> files = new ArrayList<>(List.of("src/main/java/App.java"));
        List<String> steps = new ArrayList<>(List.of("./mvnw test -Dtest=AppTest"));

        ImplementationPlan plan = ImplementationPlan.builder()
            .summary("Add endpoint")
            .phases(phases)
            .targetFiles(files)
            .verificationSteps(steps)
            .build();

        phases.add("mutated");
        List<String> immutablePhases = plan.phases();
        assertThat(immutablePhases).containsExactly("1. Write failing test", "2. Implement service");
        assertThatThrownBy(() -> immutablePhases.add("x")).isInstanceOf(UnsupportedOperationException.class);
        assertThat(plan.toBuilder().summary("Updated").build().summary()).isEqualTo("Updated");

        CognitiveExecutionResult result = CognitiveExecutionResult.builder()
            .succeeded(true)
            .approvedPlanJson("{\"summary\":\"Add endpoint\"}")
            .firstCandidateSha(CommitSha.of("1111111111111111111111111111111111111111"))
            .internalReviewTurns(1)
            .triggerSources(List.of("ARCHITECT_GATE"))
            .remediationNotes(List.of("Added @Blocking"))
            .summaryMessage("TDD & gatekeeper passed")
            .build();

        assertThat(result.succeeded()).isTrue();
        assertThat(result.internalReviewTurns()).isEqualTo(1);
        assertThat(result.toBuilder().succeeded(false).build().succeeded()).isFalse();
    }

    @Test
    @DisplayName("Given PostMortemVerdict, LessonRetrospective, and MetricLog - when built - then retain all learning attributes")
    void givenRetrospectiveModels_whenBuilt_thenRetainAllAttributes() {
        Instant now = Instant.parse("2026-12-15T10:30:00Z");

        PostMortemVerdict verdict = PostMortemVerdict.builder()
            .generalizable(true)
            .rootCauseCategory("CDI_SCOPING")
            .ruleOutcome(RuleOutcome.PROPOSED_NEW)
            .targetRuleSlug("blocking-panache-calls")
            .lessonTitle("Avoid blocking Panache on event loop")
            .lessonMarkdown("Detailed post-mortem")
            .ruleTitle("Annotate blocking Panache handlers with @Blocking")
            .ruleSummary("Use @Blocking on synchronous database paths")
            .ruleBody("Always mark blocking Panache endpoints with @Blocking.")
            .build();

        LessonRetrospective retrospective = LessonRetrospective.builder()
            .id(1L)
            .projectId(ProjectId.fromCoordinate("proj-1"))
            .taskRunId(10L)
            .taskId(TaskId.of("TASK-501"))
            .prNumber(42)
            .firstCandidateSha(CommitSha.of("aaaa"))
            .initialPrSha(CommitSha.of("bbbb"))
            .finalCommitSha(CommitSha.of("cccc"))
            .internalReviewTurns(1)
            .remoteRemediationTurns(1)
            .generalizable(true)
            .rootCauseCategory("CDI_SCOPING")
            .triggerSource("ARCHITECT_GATE,REMOTE_CI")
            .affectedPaths("src/main/java/OrderResource.java")
            .ruleOutcome(RuleOutcome.PROPOSED_NEW)
            .targetRuleSlug("blocking-panache-calls")
            .lessonMarkdownPath(".agents/lessons/TASK-501.md")
            .bm25RetrievalCount(0)
            .createdAt(now)
            .reviewedAt(now)
            .build();

        MetricLog metricLog = MetricLog.builder()
            .id(2L)
            .taskRunId(10L)
            .phaseName("RETROSPECTIVE_POSTMORTEM")
            .cognitivePhase(CognitivePhase.RETROSPECTIVE)
            .modelName("gemini-2.5-flash")
            .promptTokens(800)
            .completionTokens(200)
            .costUsd(new BigDecimal("0.002500"))
            .cacheHit(false)
            .retrievedAdrs("ADR-017")
            .createdAt(now)
            .build();

        assertThat(verdict.ruleOutcome()).isEqualTo(RuleOutcome.PROPOSED_NEW);
        assertThat(verdict.toBuilder().generalizable(false).build().generalizable()).isFalse();
        assertThat(retrospective.taskId()).isEqualTo(TaskId.of("TASK-501"));
        assertThat(retrospective.toBuilder().ruleOutcome(RuleOutcome.ACTIVE).build().ruleOutcome()).isEqualTo(RuleOutcome.ACTIVE);
        LessonRetrospective.LessonRetrospectiveBuilder missingProjectBuilder = LessonRetrospective.builder().projectId(null);
        assertThatThrownBy(missingProjectBuilder::build)
            .isInstanceOf(NullPointerException.class);
        LessonRetrospective.LessonRetrospectiveBuilder missingTaskBuilder = LessonRetrospective.builder().taskId(null);
        assertThatThrownBy(missingTaskBuilder::build)
            .isInstanceOf(NullPointerException.class);
        assertThat(metricLog.cognitivePhase()).isEqualTo(CognitivePhase.RETROSPECTIVE);
        assertThat(metricLog.toBuilder().cacheHit(true).build().cacheHit()).isTrue();
    }

    @Test
    @DisplayName("Given pre-commit models - when built - then expose dependency and security findings")
    void givenPreCommitModels_whenBuilt_thenExposeFindings() {
        DependencyCoordinate dep = new DependencyCoordinate("Maven", "org.apache.logging.log4j:log4j-core", "2.14.1");
        VulnerabilityFinding vuln = VulnerabilityFinding.builder()
            .dependencyName("org.apache.logging.log4j:log4j-core")
            .version("2.14.1")
            .advisoryId("GHSA-jfh8-c2jp-5v3q")
            .summary("Remote code execution")
            .build();
        SecretScanFinding secret = SecretScanFinding.builder()
            .filePath("src/main/resources/application.properties")
            .lineNumber(12)
            .ruleName("CURATED_SECRET_PATTERN")
            .redactionNotice("Secret pattern matched; value withheld")
            .build();
        ErrorProneSpec ep = ErrorProneSpec.builder()
            .enabled(true)
            .groupId("com.google.errorprone")
            .artifactId("error_prone_core")
            .version("2.51.0")
            .compilerArgs(List.of("-XDcompilePolicy=simple"))
            .build();

        assertThat(dep.ecosystem()).isEqualTo("Maven");
        assertThat(vuln.toBuilder().advisoryId("CVE-2021-44228").build().advisoryId()).isEqualTo("CVE-2021-44228");
        assertThat(secret.toBuilder().lineNumber(15).build().lineNumber()).isEqualTo(15);
        assertThat(ep.toBuilder().version("2.53.0").build().version()).isEqualTo("2.53.0");
    }
}
