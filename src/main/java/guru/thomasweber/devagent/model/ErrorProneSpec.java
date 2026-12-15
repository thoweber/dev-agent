package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;
import java.util.Objects;

/**
 * Declarative static-analysis compiler configuration supplied by a framework convention SPI.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record ErrorProneSpec(
    boolean enabled,
    String groupId,
    String artifactId,
    String version,
    List<String> compilerArgs
) {
    public ErrorProneSpec {
        compilerArgs = List.copyOf(Objects.requireNonNullElse(compilerArgs, List.of()));
    }
}
