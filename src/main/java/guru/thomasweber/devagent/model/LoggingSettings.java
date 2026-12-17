package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.util.Optional;

/**
 * Pure domain representation of per-session logging configuration settings (ADR-014).
 */
@RegisterForReflection
@Getter
@Accessors(fluent = true)
@EqualsAndHashCode
@ToString
@Builder(toBuilder = true)
public final class LoggingSettings {

    @Builder.Default
    private final boolean enabled = false;

    @Builder.Default
    private final String level = "WARN";

    @Builder.Default
    private final boolean fileEnabled = true;

    @Builder.Default
    private final boolean consoleEnabled = false;

    private final @Nullable String dir;

    @Builder.Default
    private final int maxFiles = 50;

    public Optional<String> dir() {
        return Optional.ofNullable(dir);
    }
}
