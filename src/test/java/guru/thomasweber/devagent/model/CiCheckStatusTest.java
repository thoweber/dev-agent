package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CiCheckStatusTest {

    @Test
    @DisplayName("Given CiCheckStatus enum - when inspecting values - then contains all lifecycle states")
    void givenEnum_whenInspected_thenContainsAllStates() {
        assertThat(CiCheckStatus.values()).containsExactly(
            CiCheckStatus.PENDING,
            CiCheckStatus.PASSED,
            CiCheckStatus.FAILED,
            CiCheckStatus.TIMED_OUT
        );
    }
}
