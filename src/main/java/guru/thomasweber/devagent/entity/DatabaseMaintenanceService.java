package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.DatabaseHealthReport;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;

import static java.util.Objects.isNull;

/**
 * Manages H2 MVStore payload tombstoning, DB-free file inspection, size-threshold checks,
 * and auto-commit JDBC {@code SHUTDOWN COMPACT} maintenance for {@code agent.mv.db} (ADR-012).
 */
@ApplicationScoped
@RegisterForReflection
public class DatabaseMaintenanceService {

    public static final Duration DEFAULT_RETENTION = Duration.ofDays(7);
    public static final long COMPACTION_THRESHOLD_BYTES = 100L * 1024L * 1024L;
    private static final String SIZE_INSPECTION_ERROR = "size inspection failed";

    private static final Logger LOG = Logger.getLogger(DatabaseMaintenanceService.class);

    private static final long MISSING_FILE_SIZE = -1L;
    private static final long INSPECTION_ERROR_SIZE = -2L;

    /**
     * Pure filesystem inspection requiring zero JPA/Hibernate/JTA initialization,
     * used by the fast-path {@code dev-agent doctor} command (ADR-001, ADR-006).
     */
    public DatabaseHealthReport inspectFileOnly(Path dbFile) {
        long sizeBytes = resolveFileSize(dbFile);
        if (sizeBytes < 0L) {
            return buildUnavailableReport(dbFile, sizeBytes);
        }
        boolean oversized = sizeBytes >= COMPACTION_THRESHOLD_BYTES;
        String suffix = oversized
            ? " — exceeds compaction threshold, run with --fix"
            : "";
        return DatabaseHealthReport.builder()
            .dbPath(dbFile)
            .sizeBytes(sizeBytes)
            .tombstoneEligibleCount(0L)
            .deletedPayloadCount(0L)
            .compacted(false)
            .status(oversized ? DatabaseHealthReport.HealthStatus.WARN : DatabaseHealthReport.HealthStatus.OK)
            .summary("Database file size: " + formatBytes(sizeBytes) + suffix)
            .build();
    }

    @Transactional
    public DatabaseHealthReport inspect(Path dbFile, Duration maxAge) {
        long sizeBytes = resolveFileSize(dbFile);
        if (sizeBytes < 0L) {
            return buildUnavailableReport(dbFile, sizeBytes);
        }
        long eligible = countEligibleForTombstone(Instant.now().minus(maxAge));
        return DatabaseHealthReport.builder()
            .dbPath(dbFile)
            .sizeBytes(sizeBytes)
            .tombstoneEligibleCount(eligible)
            .deletedPayloadCount(0L)
            .compacted(false)
            .summary("Database healthy (" + formatBytes(sizeBytes) + ", " + eligible + " expired payload(s))")
            .build();
    }

    private static DatabaseHealthReport buildUnavailableReport(Path dbFile, long sizeSentinel) {
        boolean inspectionError = sizeSentinel == INSPECTION_ERROR_SIZE;
        String summary = inspectionError
            ? "Unable to inspect database file size"
            : "Database file not created yet";
        return DatabaseHealthReport.builder()
            .dbPath(dbFile)
            .sizeBytes(0L)
            .tombstoneEligibleCount(0L)
            .deletedPayloadCount(0L)
            .compacted(false)
            .status(inspectionError ? DatabaseHealthReport.HealthStatus.WARN : DatabaseHealthReport.HealthStatus.OK)
            .error(inspectionError ? SIZE_INSPECTION_ERROR : "")
            .summary(summary)
            .build();
    }

    @Transactional
    public long pruneExpiredPayloads(Duration maxAge) {
        Instant cutoff = Instant.now().minus(maxAge);
        try {
            return StepAuditPayloadEntity.deleteOlderThan(cutoff);
        } catch (RuntimeException ex) {
            LOG.debugf(ex, "Skipped payload pruning: %s", ex.getMessage());
            return 0L;
        }
    }

    public boolean compactIfNeeded(Path dbFile, long thresholdBytes) {
        return compactIfNeededWithStatus(dbFile, thresholdBytes).compacted();
    }

    public boolean compactNow(Path dbFile) {
        return compactIfNeededWithStatus(dbFile, 0L).compacted();
    }

    public DatabaseHealthReport maintain(Path dbFile, Duration maxAge, long thresholdBytes) {
        long rawSizeBefore = resolveFileSize(dbFile);
        if (rawSizeBefore == INSPECTION_ERROR_SIZE) {
            long deleted = pruneExpiredPayloads(maxAge);
            return DatabaseHealthReport.builder()
                .dbPath(dbFile)
                .sizeBytes(0L)
                .tombstoneEligibleCount(0L)
                .deletedPayloadCount(deleted)
                .compacted(false)
                .status(DatabaseHealthReport.HealthStatus.WARN)
                .error(SIZE_INSPECTION_ERROR)
                .summary("Pruned " + deleted + " expired payload(s); unable to inspect database file size")
                .build();
        }
        long sizeBefore = Math.max(0L, rawSizeBefore);
        long deleted = pruneExpiredPayloads(maxAge);
        CompactionResult compaction = compactIfNeededWithStatus(dbFile, thresholdBytes);
        long rawSizeAfter = resolveFileSize(dbFile);
        long sizeAfter = Math.max(0L, rawSizeAfter);
        String statusDetail;
        DatabaseHealthReport.HealthStatus status = DatabaseHealthReport.HealthStatus.OK;
        String error = compaction.error();
        if (compaction.compacted()) {
            statusDetail = " (compacted from " + formatBytes(sizeBefore) + ")";
        } else if (!compaction.error().isBlank()) {
            statusDetail = " (compaction failed: " + compaction.error() + ")";
            status = DatabaseHealthReport.HealthStatus.WARN;
        } else if (rawSizeAfter == INSPECTION_ERROR_SIZE) {
            statusDetail = " (unable to inspect database file size)";
            status = DatabaseHealthReport.HealthStatus.WARN;
            error = SIZE_INSPECTION_ERROR;
        } else {
            statusDetail = " (compaction not required)";
            if (sizeAfter >= COMPACTION_THRESHOLD_BYTES) {
                status = DatabaseHealthReport.HealthStatus.WARN;
            }
        }
        String summary = "Pruned " + deleted + " expired payload(s); size=" + formatBytes(sizeAfter) + statusDetail;
        return DatabaseHealthReport.builder()
            .dbPath(dbFile)
            .sizeBytes(sizeAfter)
            .tombstoneEligibleCount(0L)
            .deletedPayloadCount(deleted)
            .compacted(compaction.compacted())
            .status(status)
            .error(error)
            .summary(summary)
            .build();
    }

    private record CompactionResult(boolean compacted, String error) {
    }

    private CompactionResult compactIfNeededWithStatus(Path dbFile, long thresholdBytes) {
        long sizeBytes = resolveFileSize(dbFile);
        if (sizeBytes == INSPECTION_ERROR_SIZE) {
            return new CompactionResult(false, SIZE_INSPECTION_ERROR);
        }
        if (sizeBytes < 0L || sizeBytes < thresholdBytes) {
            return new CompactionResult(false, "");
        }
        String rawPath = dbFile.toAbsolutePath().normalize().toString();
        if (rawPath.indexOf(';') >= 0) {
            throw new IllegalArgumentException("Database path must not contain ';' character: " + dbFile);
        }
        String basePath = rawPath.endsWith(".mv.db")
            ? rawPath.substring(0, rawPath.length() - ".mv.db".length())
            : rawPath;
        String jdbcUrl = "jdbc:h2:file:" + basePath + ";AUTO_SERVER=TRUE;IFEXISTS=TRUE;LOCK_TIMEOUT=2000";
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             Statement statement = connection.createStatement()) {
            connection.setAutoCommit(true);
            statement.execute("SHUTDOWN COMPACT");
            return new CompactionResult(true, "");
        } catch (SQLException ex) {
            LOG.debugf(ex, "SHUTDOWN COMPACT failed for %s: %s", dbFile, ex.getMessage());
            String message = isNull(ex.getMessage()) ? ex.getClass().getSimpleName() : ex.getMessage();
            return new CompactionResult(false, message);
        }
    }

    private long countEligibleForTombstone(Instant cutoff) {
        try {
            return StepAuditPayloadEntity.countOlderThan(cutoff);
        } catch (RuntimeException ex) {
            LOG.debugf(ex, "Unable to count expired payloads: %s", ex.getMessage());
            return 0L;
        }
    }

    private static long resolveFileSize(Path dbFile) {
        if (!Files.exists(dbFile)) {
            return MISSING_FILE_SIZE;
        }
        try {
            return Files.size(dbFile);
        } catch (IOException ex) {
            LOG.debugf(ex, "Unable to read database size for %s", dbFile);
            return INSPECTION_ERROR_SIZE;
        }
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return (bytes / 1024L) + " KB";
        }
        return (bytes / (1024L * 1024L)) + " MB";
    }
}
