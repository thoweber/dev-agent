package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.nio.file.Path;

/**
 * Immutable summary of H2 MVStore storage health and maintenance operations.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record DatabaseHealthReport(
    Path dbPath,
    long sizeBytes,
    long tombstoneEligibleCount,
    long deletedPayloadCount,
    boolean compacted,
    String summary
) {
}
