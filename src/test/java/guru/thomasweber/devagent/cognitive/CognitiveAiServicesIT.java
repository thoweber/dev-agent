package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.ImplementationPlan;
import guru.thomasweber.devagent.model.PostMortemVerdict;
import guru.thomasweber.devagent.model.RuleOutcome;
import guru.thomasweber.devagent.workspace.WorktreeExecutionContext;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class CognitiveAiServicesIT {

    @TempDir
    Path tempDir;

    @Inject
    FullStackPlannerAiService plannerAiService;

    @Inject
    FullStackCodeSynthesizerAiService codeSynthesizerAiService;

    @Inject
    UniversalArchitectGatekeeperAiService gatekeeperAiService;

    @Test
    @DisplayName("Given real Quarkus-LangChain4j proxies - when planner, coder, and conductPostMortem invoked - then bind templates and deserialize verdicts")
    void givenRealCognitiveProxies_whenInvoked_thenBindAndDeserializeCleanly() throws Exception {
        ImplementationPlan plan = plannerAiService.draftPlan(
            "Add health endpoint",
            "Use AssertJ",
            "- [ADR-001] Native CLI",
            "Framework: Quarkus"
        );
        assertThat(plan).isNotNull();
        assertThat(plan.summary()).contains("Offline test implementation plan");
        assertThat(plan.phases()).isNotEmpty();

        String coderOutput = WorktreeExecutionContext.runInWorktree(tempDir, () ->
            codeSynthesizerAiService.executeImplementationStep(
                "TASK-IT-COG-1",
                "Write failing test",
                "Use AssertJ",
                "- [ADR-003] Workspace Path Jail",
                "Framework: Quarkus"
            )
        );
        assertThat(coderOutput).contains("offline test stub");

        PostMortemVerdict verdict = gatekeeperAiService.conductPostMortem(
            "diff --git a/App.java b/App.java",
            "turns=1",
            "No existing learned rules"
        );
        assertThat(verdict).isNotNull();
        assertThat(verdict.ruleOutcome()).isEqualTo(RuleOutcome.NO_RULE);
    }
}
