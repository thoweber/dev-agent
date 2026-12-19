package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.DatabaseHealthReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseMaintenanceServiceTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given missing DB file - when inspect runs - then reports not created yet without opening JDBC")
    void testInspectMissingFile() {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();
        Path dbFile = tempDir.resolve("missing.mv.db");

        DatabaseHealthReport report = service.inspect(dbFile, Duration.ofDays(7));

        assertThat(report.sizeBytes()).isZero();
        assertThat(report.compacted()).isFalse();
        assertThat(report.summary()).contains("not created yet");
    }

    @Test
    @DisplayName("Given existing byte-sized, KB-sized, and MB-sized DB files - when inspect runs - then formats sizes and falls back safely without Panache")
    void testInspectFormatsSizesWithoutPanache() throws IOException {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();

        Path bytesFile = tempDir.resolve("bytes.mv.db");
        Files.write(bytesFile, new byte[120]);
        assertThat(service.inspect(bytesFile, Duration.ofDays(7)).summary()).contains("120 B");

        Path kbFile = tempDir.resolve("kb.mv.db");
        Files.write(kbFile, new byte[2048]);
        assertThat(service.inspect(kbFile, Duration.ofDays(7)).summary()).contains("2 KB");

        Path mbFile = tempDir.resolve("mb.mv.db");
        Files.write(mbFile, new byte[1024 * 1024]);
        assertThat(service.inspect(mbFile, Duration.ofDays(7)).summary()).contains("1 MB");
    }

    @Test
    @DisplayName("Given DB file below and above threshold without Panache runtime - when maintaining - then skips below threshold and catches unavailable compact safely")
    void testMaintainAndCompactionBranches() throws IOException {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();
        Path smallFile = tempDir.resolve("small.mv.db");
        Files.write(smallFile, new byte[512]);

        DatabaseHealthReport skipped = service.maintain(smallFile, Duration.ofDays(7), 1024L);
        assertThat(skipped.compacted()).isFalse();
        assertThat(skipped.deletedPayloadCount()).isZero();
        assertThat(skipped.summary()).contains("compaction not required");

        assertThat(service.compactIfNeeded(smallFile, 256L)).isFalse();
        assertThat(service.pruneExpiredPayloads(Duration.ofDays(7))).isZero();
    }
}
