package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Aggregate CI check-run verification state.
 */
@RegisterForReflection
public enum CiCheckStatus {
    PENDING,
    PASSED,
    FAILED,
    TIMED_OUT
}
