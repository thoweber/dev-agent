package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Dependency coordinate extracted from build descriptors for OSV.dev auditing (ADR-018).
 */
@RegisterForReflection
public record DependencyCoordinate(
    String ecosystem,
    String name,
    String version
) {
}
