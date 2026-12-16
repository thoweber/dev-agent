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

    public static class ImplementationPlanBuilder {
        private String summary = "";
        private List<String> phases = List.of();
        private List<String> targetFiles = List.of();
        private List<String> verificationSteps = List.of();
    }
}
