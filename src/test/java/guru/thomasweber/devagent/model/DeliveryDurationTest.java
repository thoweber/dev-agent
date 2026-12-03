package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeliveryDurationTest {

    @ParameterizedTest
    @CsvSource({
        "20m, 1200",
        "45s, 45",
        "2h, 7200",
        "500ms, 0",
        "PT30S, 30",
        "  15m  , 900"
    })
    @DisplayName("Given valid duration expression - when parsed - then returns expected Duration")
    void givenValidDuration_whenParsed_thenReturnsDuration(String raw, long expectedSeconds) {
        Duration parsed = DeliveryDuration.parse(raw, Duration.ofSeconds(10));

        assertThat(parsed.toSeconds()).isEqualTo(expectedSeconds);
    }

    @Test
    @DisplayName("Given null or blank duration - when parsed - then returns fallback Duration")
    void givenNullOrBlank_whenParsed_thenReturnsFallback() {
        Duration fallback = Duration.ofSeconds(25);

        assertThat(DeliveryDuration.parse(null, fallback)).isEqualTo(fallback);
        assertThat(DeliveryDuration.parse("   ", fallback)).isEqualTo(fallback);
    }

    @Test
    @DisplayName("Given invalid or negative duration - when parsed - then throws IllegalArgumentException")
    void givenInvalidDuration_whenParsed_thenThrowsException() {
        Duration fallback = Duration.ofSeconds(10);

        assertThatThrownBy(() -> DeliveryDuration.parse("-5s", fallback))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Invalid duration");
        assertThatThrownBy(() -> DeliveryDuration.parse("abc", fallback))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeliveryDuration.parse("0s", fallback))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeliveryDuration.parse("0ms", fallback))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeliveryDuration.parse("PT0S", fallback))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
