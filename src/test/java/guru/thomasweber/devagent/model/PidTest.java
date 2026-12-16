package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PidTest {

    @Test
    @DisplayName("Given Pid.NONE - when checking isPresent - then returns false and value is zero")
    void givenPidNone_whenCheckingIsPresent_thenReturnsFalse() {
        assertThat(Pid.NONE.value()).isZero();
        assertThat(Pid.NONE.isPresent()).isFalse();
    }

    @Test
    @DisplayName("Given positive pid - when creating via Pid.of - then isPresent is true")
    void givenPositivePid_whenCreating_thenIsPresentIsTrue() {
        Pid pid = Pid.of(4242L);

        assertThat(pid.value()).isEqualTo(4242L);
        assertThat(pid.isPresent()).isTrue();
    }

    @Test
    @DisplayName("Given negative pid - when constructing Pid - then throws IllegalArgumentException")
    void givenNegativePid_whenConstructing_thenThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> Pid.of(-1L))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("pid");
    }
}
