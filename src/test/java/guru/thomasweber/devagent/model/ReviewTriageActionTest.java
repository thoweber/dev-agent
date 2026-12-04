package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewTriageActionTest {

    @Test
    @DisplayName("Given ReviewTriageAction enum - when inspecting values - then includes 3-way actions and human override")
    void givenEnum_whenInspected_thenIncludesAllActions() {
        assertThat(ReviewTriageAction.values()).containsExactly(
            ReviewTriageAction.ACCEPT_AND_FIX,
            ReviewTriageAction.REBUT_WITH_ADR,
            ReviewTriageAction.DISMISS,
            ReviewTriageAction.DEFER_TO_HUMAN
        );
    }
}
