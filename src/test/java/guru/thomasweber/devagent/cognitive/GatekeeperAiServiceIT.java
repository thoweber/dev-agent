package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.GateVerdict;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class GatekeeperAiServiceIT {

    @Inject
    UniversalArchitectGatekeeperAiService gatekeeperAiService;

    @Test
    @DisplayName("Given real Quarkus-LangChain4j proxy for UniversalArchitectGatekeeperAiService - when evaluate called - then binds templates and deserializes GateVerdict")
    void givenRealGatekeeperProxy_whenEvaluateCalled_thenDeserializesGateVerdict() {
        GateVerdict verdict = gatekeeperAiService.evaluate(
            "class Sample { void run() {} }",
            "- [ADR-003] Workspace Path Jail"
        );

        assertThat(verdict).isNotNull();
        assertThat(verdict.approved()).isTrue();
        assertThat(verdict.summary()).contains("Invariants verified");
    }
}
