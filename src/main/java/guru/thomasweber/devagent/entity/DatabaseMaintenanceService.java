package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.DatabaseHealthReport;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

/**
 * Manages H2 MVStore payload tombstoning, size-threshold checks, and safe {@code SHUTDOWN COMPACT}
 * maintenance for {@code ~/.config/dev-agent/data/agent.mv.db} (ADR-012).
 */
@ApplicationScoped
@RegisterForReflection
public class DatabaseMaintenanceService {

    public static final Duration DEFAULT_RETENTION = Duration.ofDays(7);
    public static final long COMPACTION_THRESHOLD_BYTES = 100L * 1024L * 1024L;

    private static final Logger LOG = Logger.getLogger(DatabaseMaintenanceService.class);

    @Transactional
    public DatabaseHealthReport inspect(Path dbFile, Duration maxAge) {
        long sizeBytes = resolveFileSize(dbFile);
        if (sizeBytes < 0L) {
            return DatabaseHealthReport.builder()
                .dbPath(dbFile)
                .sizeBytes(0L)
                .tombstoneEligibleCount(0L)
                .deletedPayloadCount(0L)
                .compacted(false)
                .summary("Database file not created yet")
                .build();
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
        long sizeBytes = resolveFileSize(dbFile);
        if (sizeBytes < thresholdBytes) {
            return false;
        }
        return compactNow();
    }

    public boolean compactNow() {
        try {
            StepAuditPayloadEntity.getEntityManager().createNativeQuery("SHUTDOWN COMPACT").executeUpdate();
            return true;
        } catch (RuntimeException ex) {
            LOG.debugf(ex, "Skipped SHUTDOWN COMPACT (database busy or unavailable): %s", ex.getMessage());
            return false;
        }
    }

    public DatabaseHealthReport maintain(Path dbFile, Duration maxAge, long thresholdBytes) {
        long sizeBefore = Math.max(0L, resolveFileSize(dbFile));
        long deleted = pruneExpiredPayloads(maxAge);
        boolean compacted = compactIfNeeded(dbFile, thresholdBytes);
        long sizeAfter = Math.max(0L, resolveFileSize(dbFile));
        String summary = "Pruned " + deleted + " expired payload(s); size=" + formatBytes(sizeAfter)
            + (compacted ? " (compacted from " + formatBytes(sizeBefore) + ")" : " (compaction not required)");
        return DatabaseHealthReport.builder()
            .dbPath(dbFile)
            .sizeBytes(sizeAfter)
            .tombstoneEligibleCount(0L)
            .deletedPayloadCount(deleted)
            .compacted(compacted)
            .summary(summary)
            .build();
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
            return -1L;
        }
        try {
            return Files.size(dbFile);
        } catch (IOException ex) {
            LOG.debugf(ex, "Unable to read database size for %s", dbFile);
            return -1L;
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
