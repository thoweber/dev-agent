package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.DatabaseHealthReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mockStatic;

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
        assertThat(service.inspectFileOnly(smallFile).summary()).contains("512 B");
        assertThat(service.inspectFileOnly(tempDir.resolve("absent.mv.db")).summary()).contains("not created yet");
    }

    @Test
    @DisplayName("Given real file-backed H2 DB - when maintaining with zero threshold - then compacts successfully and reports size delta")
    void testRealFileBackedCompactionSucceeds() throws Exception {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();
        Path dbBase = tempDir.resolve("unit-compact");
        Path dbFile = tempDir.resolve("unit-compact.mv.db");
        try (Connection conn = DriverManager.getConnection("jdbc:h2:file:" + dbBase);
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE t (id INT PRIMARY KEY)");
        }
        DatabaseHealthReport report = service.maintain(dbFile, Duration.ofDays(7), 0L);
        assertThat(report.compacted()).isTrue();
        assertThat(report.status()).isEqualTo(DatabaseHealthReport.HealthStatus.OK);
        assertThat(report.summary()).contains("compacted from");
        assertThat(service.compactNow(tempDir.resolve("absent-now.mv.db"))).isFalse();
    }

    @Test
    @DisplayName("Given corrupt existing H2 file and non-.mv.db suffix - when maintaining - then reports compaction failed with WARN status")
    void testRealCompactionFailureAndNonMvDbSuffix() throws IOException {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();
        Path corruptDb = tempDir.resolve("corrupt.mv.db");
        Files.writeString(corruptDb, "not-a-valid-h2-database-header");

        DatabaseHealthReport failed = service.maintain(corruptDb, Duration.ofDays(7), 0L);
        assertThat(failed.compacted()).isFalse();
        assertThat(failed.status()).isEqualTo(DatabaseHealthReport.HealthStatus.WARN);
        assertThat(failed.error()).isNotBlank();
        assertThat(failed.summary()).contains("compaction failed");

        Path noSuffix = tempDir.resolve("custom-no-suffix");
        Files.writeString(noSuffix, "not-a-valid-h2-database-header");
        assertThat(service.maintain(noSuffix, Duration.ofDays(7), 0L).status())
            .isEqualTo(DatabaseHealthReport.HealthStatus.WARN);
    }

    @Test
    @DisplayName("Given DB file at or above compaction threshold - when inspectFileOnly runs - then marks WARN")
    void testInspectFileOnlyThresholdWarn() throws IOException {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();
        Path dbFile = tempDir.resolve("big.mv.db");
        Files.write(dbFile, new byte[16]);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            filesMock.when(() -> Files.exists(dbFile)).thenReturn(true);
            filesMock.when(() -> Files.size(dbFile)).thenReturn(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES);

            DatabaseHealthReport report = service.inspectFileOnly(dbFile);
            assertThat(report.status()).isEqualTo(DatabaseHealthReport.HealthStatus.WARN);
            assertThat(report.summary()).contains("exceeds compaction threshold");
        }
    }

    @Test
    @DisplayName("Given dbFile path containing semicolon - when compacting - then rejects before opening JDBC")
    void testRejectsSemicolonInDbPath() throws IOException {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();
        Path injected = tempDir.resolve("evil;INIT=RUNSCRIPT.mv.db");
        Files.writeString(injected, "data");

        assertThatThrownBy(() -> service.compactNow(injected))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining(";");
    }

    @Test
    @DisplayName("Given IOException reading existing DB file size - when inspecting - then distinguishes inspection error from missing file")
    void testInspectSizeIoExceptionReportedSeparately() throws IOException {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();
        Path dbFile = tempDir.resolve("unreadable.mv.db");
        Files.write(dbFile, new byte[128]);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            filesMock.when(() -> Files.exists(dbFile)).thenReturn(true);
            filesMock.when(() -> Files.size(dbFile)).thenThrow(new IOException("permission denied"));

            DatabaseHealthReport report = service.inspectFileOnly(dbFile);
            assertThat(report.summary()).contains("Unable to inspect database file size");
            assertThat(report.summary()).doesNotContain("not created yet");
            assertThat(report.status()).isEqualTo(DatabaseHealthReport.HealthStatus.WARN);

            DatabaseHealthReport maintained = service.maintain(dbFile, Duration.ofDays(7), 0L);
            assertThat(maintained.status()).isEqualTo(DatabaseHealthReport.HealthStatus.WARN);
            assertThat(maintained.error()).isEqualTo("size inspection failed");
            assertThat(maintained.summary()).contains("unable to inspect database file size");
        }
    }

    @Test
    @DisplayName("Given Files.size fails only after pruning - when maintaining below threshold - then reports WARN with size inspection error")
    void testMaintainDetectsSizeInspectionFailureAfterPrune() throws IOException {
        DatabaseMaintenanceService service = new DatabaseMaintenanceService();
        Path dbFile = tempDir.resolve("flaky-after-prune.mv.db");
        Files.write(dbFile, new byte[64]);

        try (MockedStatic<Files> filesMock = mockStatic(Files.class)) {
            filesMock.when(() -> Files.exists(dbFile)).thenReturn(true);
            filesMock.when(() -> Files.size(dbFile))
                .thenReturn(64L)
                .thenReturn(64L)
                .thenThrow(new IOException("I/O error after prune"));

            DatabaseHealthReport report = service.maintain(dbFile, Duration.ofDays(7), 1024L);
            assertThat(report.status()).isEqualTo(DatabaseHealthReport.HealthStatus.WARN);
            assertThat(report.error()).isEqualTo("size inspection failed");
            assertThat(report.summary()).contains("unable to inspect database file size");
        }
    }
}
