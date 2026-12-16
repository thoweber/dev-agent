package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Severity levels for {@link DiagnosticEvent} payloads.
 */
@RegisterForReflection
public enum DiagnosticLevel {
    INFO,
    WARN,
    ERROR
}
