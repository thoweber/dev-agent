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
    HealthStatus status,
    String error,
    String summary
) {

    public enum HealthStatus {
        OK,
        WARN
    }

    public static DatabaseHealthReportBuilder builder() {
        return new DatabaseHealthReportBuilder()
            .status(HealthStatus.OK)
            .error("")
            .summary("");
    }
}
