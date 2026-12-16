package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;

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
        phases = List.copyOf(phases);
        targetFiles = List.copyOf(targetFiles);
        verificationSteps = List.copyOf(verificationSteps);
    }

    public static ImplementationPlanBuilder builder() {
        return new ImplementationPlanBuilder()
            .summary("")
            .phases(List.of())
            .targetFiles(List.of())
            .verificationSteps(List.of());
    }
}
