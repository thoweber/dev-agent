package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewTriageDecisionTest {

    @Test
    @DisplayName("Given ReviewTriageDecision builder - when built and copied - then retains action and ADR citation")
    void givenBuilder_whenBuilt_thenRetainsFields() {
        ReviewTriageDecision decision = ReviewTriageDecision.builder()
            .action(ReviewTriageAction.REBUT_WITH_ADR)
            .summary("Zero-copy required")
            .replyBody("Per ADR-008...")
            .citedAdrId("ADR-008")
            .targetFilePath("src/Main.java")
            .build();

        assertThat(decision.action()).isEqualTo(ReviewTriageAction.REBUT_WITH_ADR);
        assertThat(decision.citedAdrId()).isEqualTo("ADR-008");
        assertThat(decision.toBuilder().action(ReviewTriageAction.DISMISS).build().action())
            .isEqualTo(ReviewTriageAction.DISMISS);
    }
}
