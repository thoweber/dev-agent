package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;
import java.util.Objects;

/**
 * Phased implementation plan emitted by the planner persona.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record ImplementationPlan(
    String summary,
    List<String> phases,
    List<String> targetFiles,
    List<String> verificationSteps
) {
    public ImplementationPlan {
        phases = List.copyOf(Objects.requireNonNullElse(phases, List.of()));
        targetFiles = List.copyOf(Objects.requireNonNullElse(targetFiles, List.of()));
        verificationSteps = List.copyOf(Objects.requireNonNullElse(verificationSteps, List.of()));
    }
}
