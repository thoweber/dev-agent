package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LoggingSettingsTest {

    @Test
    @DisplayName("Given LoggingSettings builder - when built with defaults and overrides - then exposes pure domain values")
    void givenBuilder_whenBuilt_thenExposesDefaultsAndOverrides() {
        LoggingSettings defaults = LoggingSettings.builder().build();
        assertThat(defaults.enabled()).isFalse();
        assertThat(defaults.level()).isEqualTo("WARN");
        assertThat(defaults.fileEnabled()).isTrue();
        assertThat(defaults.consoleEnabled()).isFalse();
        assertThat(defaults.dir()).isEmpty();
        assertThat(defaults.maxFiles()).isEqualTo(50);

        LoggingSettings custom = defaults.toBuilder()
            .enabled(true)
            .level("DEBUG")
            .consoleEnabled(true)
            .dir("/tmp/logs")
            .maxFiles(10)
            .build();
        assertThat(custom.enabled()).isTrue();
        assertThat(custom.level()).isEqualTo("DEBUG");
        assertThat(custom.consoleEnabled()).isTrue();
        assertThat(custom.dir()).contains("/tmp/logs");
        assertThat(custom.maxFiles()).isEqualTo(10);
    }
}
