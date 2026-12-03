package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.CodeRabbitTriageAiService;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.model.ReviewTriageAction;
import guru.thomasweber.devagent.model.ReviewTriageDecision;
import guru.thomasweber.devagent.tool.CodeWorkspaceTools;
import guru.thomasweber.devagent.workspace.WorktreeExecutionContext;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class RemoteAiServicesIT {

    @TempDir
    Path tempDir;

    @Inject
    CodeRabbitTriageAiService triageAiService;

    @Inject
    RemoteRemediationAiService remediationAiService;

    @Test
    @DisplayName("Given real Quarkus-LangChain4j proxy for CodeRabbitTriageAiService - when classify called - then deserializes ReviewTriageDecision from supplier")
    void givenRealTriageProxy_whenClassifyCalled_thenDeserializesDecision() {
        ReviewTriageDecision decision = triageAiService.classify(
            "File: src/App.java Line: 10\n[coderabbitai[bot]]: Style suggestion",
            "- [ADR-003] Workspace Path Jail"
        );

        assertThat(decision).isNotNull();
        assertThat(decision.action()).isEqualTo(ReviewTriageAction.DISMISS);
        assertThat(decision.replyBody()).contains("test mode");
    }

    @Test
    @DisplayName("Given real Quarkus-LangChain4j proxy for RemoteRemediationAiService - when remediation methods invoked inside worktree scope - then bind templates and tools cleanly")
    void givenRealRemediationProxy_whenInvoked_thenBindsTemplatesAndTools() throws Exception {
        WorktreeExecutionContext.runInWorktree(tempDir, () ->
            CodeWorkspaceTools.runInRemoteRemediationScope(() -> {
                String ciOut = remediationAiService.remediateCiFailure("[ERROR] compile error", "Use Java 25", "[ADR-002]");
                String sonarOut = remediationAiService.remediateSonarIssues("java:S1144 unused method", "Use Java 25", "[ADR-002]");
                String reviewOut = remediationAiService.applyReviewFix("Null guard missing", "Use Java 25", "[ADR-003]");

                assertThat(ciOut).contains("Remediation completed");
                assertThat(sonarOut).contains("Remediation completed");
                assertThat(reviewOut).contains("Remediation completed");
                return null;
            })
        );
    }
}
