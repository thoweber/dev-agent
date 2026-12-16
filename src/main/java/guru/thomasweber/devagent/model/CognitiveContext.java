package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;

/**
 * Immutable cognitive context payload bundling workspace rules, top BM25 ADRs,
 * and active Axis 2 framework conventions (ADR-001, ADR-002, ADR-005).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record CognitiveContext(
    String rulesContext,
    List<ArchitecturalRecord> adrs,
    String formattedAdrs,
    String frameworkGuidance
) {
    public CognitiveContext {
        adrs = List.copyOf(adrs);
    }

    public static CognitiveContext empty() {
        return CognitiveContext.builder().build();
    }

    public static class CognitiveContextBuilder {
        private String rulesContext = "";
        private List<ArchitecturalRecord> adrs = List.of();
        private String formattedAdrs = "";
        private String frameworkGuidance = "";
    }
}
