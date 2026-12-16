package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.util.List;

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
        compilerArgs = List.copyOf(compilerArgs);
    }

    public static ErrorProneSpecBuilder builder() {
        return new ErrorProneSpecBuilder()
            .groupId("")
            .artifactId("")
            .version("")
            .compilerArgs(List.of());
    }
}
