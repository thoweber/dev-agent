package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LogVerbosityTest {

    @Test
    @DisplayName("Given verbosity counts 0 through 5 - when mapped - then matches exact dev-agent and root level names")
    void givenVerbosityCounts_whenMapped_thenMatchesExactLevels() {
        assertThat(LogVerbosity.fromVerbosityCount(-1)).isEqualTo(LogVerbosity.OFF);
        assertThat(LogVerbosity.fromVerbosityCount(0)).isEqualTo(LogVerbosity.OFF);
        assertThat(LogVerbosity.fromVerbosityCount(1)).isEqualTo(LogVerbosity.WARN);
        assertThat(LogVerbosity.fromVerbosityCount(2)).isEqualTo(LogVerbosity.INFO);
        assertThat(LogVerbosity.fromVerbosityCount(3)).isEqualTo(LogVerbosity.DEBUG);
        assertThat(LogVerbosity.fromVerbosityCount(4)).isEqualTo(LogVerbosity.ALL);
        assertThat(LogVerbosity.fromVerbosityCount(7)).isEqualTo(LogVerbosity.ALL);

        assertThat(LogVerbosity.OFF.isEnabled()).isFalse();
        assertThat(LogVerbosity.OFF.devAgentLevelName()).isEqualTo("OFF");
        assertThat(LogVerbosity.OFF.rootLevelName()).isEqualTo("OFF");
        assertThat(LogVerbosity.OFF.verbosityCount()).isZero();

        assertThat(LogVerbosity.WARN.isEnabled()).isTrue();
        assertThat(LogVerbosity.WARN.devAgentLevelName()).isEqualTo("WARN");
        assertThat(LogVerbosity.WARN.rootLevelName()).isEqualTo("WARN");
        assertThat(LogVerbosity.WARN.verbosityCount()).isEqualTo(1);

        assertThat(LogVerbosity.INFO.devAgentLevelName()).isEqualTo("INFO");
        assertThat(LogVerbosity.INFO.rootLevelName()).isEqualTo("INFO");
        assertThat(LogVerbosity.INFO.verbosityCount()).isEqualTo(2);

        assertThat(LogVerbosity.DEBUG.devAgentLevelName()).isEqualTo("DEBUG");
        assertThat(LogVerbosity.DEBUG.rootLevelName()).isEqualTo("INFO");
        assertThat(LogVerbosity.DEBUG.verbosityCount()).isEqualTo(3);

        assertThat(LogVerbosity.ALL.devAgentLevelName()).isEqualTo("ALL");
        assertThat(LogVerbosity.ALL.rootLevelName()).isEqualTo("DEBUG");
        assertThat(LogVerbosity.ALL.verbosityCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("Given string level values - when parsed - then normalizes valid names and rejects invalid inputs")
    void givenStringLevels_whenParsed_thenNormalizesOrRejects() {
        assertThat(LogVerbosity.parse("off")).isEqualTo(LogVerbosity.OFF);
        assertThat(LogVerbosity.parse("warn")).isEqualTo(LogVerbosity.WARN);
        assertThat(LogVerbosity.parse("ERROR")).isEqualTo(LogVerbosity.WARN);
        assertThat(LogVerbosity.parse(" info ")).isEqualTo(LogVerbosity.INFO);
        assertThat(LogVerbosity.parse("debug")).isEqualTo(LogVerbosity.DEBUG);
        assertThat(LogVerbosity.parse("trace")).isEqualTo(LogVerbosity.ALL);
        assertThat(LogVerbosity.parse("ALL")).isEqualTo(LogVerbosity.ALL);

        assertThatThrownBy(() -> LogVerbosity.parse("  ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LogVerbosity.parse("VERBOSE")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Given CLI count and LoggingSettings - when resolveEffective called - then CLI flags override settings")
    void givenCliAndLoggingSettings_whenResolveEffective_thenAppliesPrecedence() {
        LoggingSettings disabledSettings = LoggingSettings.builder().build();
        LoggingSettings enabledDebugSettings = LoggingSettings.builder()
            .enabled(true)
            .level("DEBUG")
            .build();

        assertThat(LogVerbosity.resolveEffective(0, disabledSettings)).isEqualTo(LogVerbosity.OFF);
        assertThat(LogVerbosity.resolveEffective(0, enabledDebugSettings)).isEqualTo(LogVerbosity.DEBUG);
        assertThat(LogVerbosity.resolveEffective(1, enabledDebugSettings)).isEqualTo(LogVerbosity.WARN);
        assertThat(LogVerbosity.resolveEffective(4, disabledSettings)).isEqualTo(LogVerbosity.ALL);
    }
}
