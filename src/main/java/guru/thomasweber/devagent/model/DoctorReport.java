package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;

/**
 * Immutable aggregate diagnostic report emitted by {@code dev-agent doctor}.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record DoctorReport(
    boolean healthy,
    boolean fixRequested,
    List<DoctorCheckResult> checks,
    List<String> prunedWorktrees
) {
}
