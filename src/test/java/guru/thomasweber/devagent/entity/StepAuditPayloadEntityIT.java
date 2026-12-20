package guru.thomasweber.devagent.entity;

import guru.thomasweber.devagent.model.DatabaseHealthReport;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStateChangeEvent;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.workspace.SanitizedOutput;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class StepAuditPayloadEntityIT {

    @Inject
    TaskPersistenceService persistenceService;

    @Inject
    DatabaseMaintenanceService maintenanceService;

    @TempDir
    Path tempDir;

    @BeforeEach
    void cleanup() {
        QuarkusTransaction.requiringNew().run(() -> {
            StepAuditPayloadEntity.deleteAll();
            StepAuditEntity.deleteAll();
            TaskRunEntity.deleteAll();
        });
    }

    @Test
    @DisplayName("Given step output exceeding 4096 chars - when recorded via TaskPersistenceService - then compresses into StepAuditPayloadEntity and round-trips transparently")
    void testOversizedPayloadCompressionRoundTrip() {
        ProjectId projectId = ProjectId.fromCoordinate("github.com/test/cycle6-lob");
        TaskId taskId = TaskId.of("TASK-LOB-1");
        SecretRedactionFilter filter = new SecretRedactionFilter();
        String longOutput = ("BUILD OUTPUT line with secret ghp_1234567890abcdefghijklmnopqrstuvwxyz\n").repeat(120);
        SanitizedOutput sanitized = SanitizedOutput.of(longOutput, filter);

        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .projectId(projectId)
            .taskId(taskId)
            .newStatus(TaskStatus.VERIFYING)
            .phaseName("MAVEN_COMPILE")
            .timestamp(Instant.now())
            .build();

        persistenceService.recordStateChange(event, sanitized);

        // Lambda required: Panache bytecode enhancer rewrites static calls in lambdas, not method references
        @SuppressWarnings("java:S1612")
        long payloadCount = QuarkusTransaction.requiringNew().call(() -> StepAuditPayloadEntity.count());
        assertThat(payloadCount).isEqualTo(1L);

        StepAuditPayloadEntity stored = QuarkusTransaction.requiringNew().call(() ->
            StepAuditPayloadEntity.<StepAuditPayloadEntity>findAll().firstResult()
        );
        assertThat(stored.codec).isEqualTo(PayloadCodec.CODEC_GZIP);
        assertThat(stored.outputBlob).isNotNull().hasSizeLessThan(sanitized.value().length() / 4);
        assertThat(stored.decompressOutput()).doesNotContain("ghp_1234567890abcdefghijklmnopqrstuvwxyz");
        assertThat(stored.decompressOutput()).isEqualTo(sanitized.value());

        Long stepAuditId = QuarkusTransaction.requiringNew().call(() ->
            StepAuditPayloadEntity.<StepAuditPayloadEntity>findAll().firstResult().stepAudit.id
        );
        assertThat(QuarkusTransaction.requiringNew().call(() -> StepAuditPayloadEntity.findByStepAuditId(stepAuditId)))
            .isPresent();

        TaskRun reloaded = persistenceService.findByProjectAndTask(projectId, taskId).orElseThrow();
        assertThat(reloaded.steps()).hasSize(1);
        assertThat(reloaded.steps().getFirst().outputSummary()).isEqualTo(sanitized.value());
    }

    @Test
    @DisplayName("Given expired and fresh payload rows - when pruneExpiredPayloads runs - then deletes only rows older than retention cutoff")
    void testPruneExpiredPayloads() {
        SecretRedactionFilter filter = new SecretRedactionFilter();
        Instant now = Instant.now();

        QuarkusTransaction.requiringNew().run(() -> {
            TaskRunEntity task = new TaskRunEntity();
            task.projectId = ProjectId.fromCoordinate("github.com/test/cycle6-prune").idString();
            task.taskId = "TASK-PRUNE-1";
            task.status = TaskStatus.COMPLETED;
            task.currentPhase = "DONE";
            task.createdAt = now;
            task.updatedAt = now;
            task.persist();

            StepAuditEntity oldStep = new StepAuditEntity();
            oldStep.taskRun = task;
            oldStep.toolName = "OLD_TOOL";
            oldStep.createdAt = now.minus(10, ChronoUnit.DAYS);
            oldStep.persist();

            StepAuditPayloadEntity oldPayload = new StepAuditPayloadEntity();
            oldPayload.stepAudit = oldStep;
            oldPayload.setCompressedInput(SanitizedOutput.of("old-input-secret", filter));
            oldPayload.setCompressedOutput(SanitizedOutput.of("old-output", filter));
            oldPayload.createdAt = now.minus(10, ChronoUnit.DAYS);
            oldPayload.persist();

            StepAuditEntity freshStep = new StepAuditEntity();
            freshStep.taskRun = task;
            freshStep.toolName = "FRESH_TOOL";
            freshStep.createdAt = now;
            freshStep.persist();

            StepAuditPayloadEntity freshPayload = new StepAuditPayloadEntity();
            freshPayload.stepAudit = freshStep;
            freshPayload.setCompressedOutput(SanitizedOutput.of("fresh-output", filter));
            freshPayload.createdAt = now;
            freshPayload.persist();
        });

        long expiredCount = QuarkusTransaction.requiringNew().call(() ->
            StepAuditPayloadEntity.countOlderThan(now.minus(7, ChronoUnit.DAYS))
        );
        assertThat(expiredCount).isEqualTo(1L);

        long deleted = maintenanceService.pruneExpiredPayloads(Duration.ofDays(7));
        assertThat(deleted).isEqualTo(1L);
        // Lambda required: Panache bytecode enhancer rewrites static calls in lambdas, not method references
        @SuppressWarnings("java:S1612")
        long remaining = QuarkusTransaction.requiringNew().call(() -> StepAuditPayloadEntity.count());
        assertThat(remaining).isEqualTo(1L);
    }

    @Test
    @DisplayName("Given missing database file - when inspect runs - then reports not created without failing")
    void testInspectMissingDatabaseFile() {
        Path missingDb = tempDir.resolve("nonexistent-agent.mv.db");

        DatabaseHealthReport report = maintenanceService.inspect(missingDb, Duration.ofDays(7));

        assertThat(report.sizeBytes()).isZero();
        assertThat(report.compacted()).isFalse();
        assertThat(report.summary()).contains("not created yet");
    }

    @Test
    @DisplayName("Given small database file below threshold - when maintain runs - then skips compaction safely")
    void testMaintainSkipsCompactionBelowThreshold() throws IOException {
        Path dbFile = tempDir.resolve("small-agent.mv.db");
        Files.writeString(dbFile, "placeholder-bytes");

        DatabaseHealthReport report = maintenanceService.maintain(
            dbFile, Duration.ofDays(7), DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES
        );

        assertThat(report.compacted()).isFalse();
        assertThat(report.sizeBytes()).isGreaterThan(0L);
        assertThat(report.summary()).contains("compaction not required");
    }

    @Test
    @DisplayName("Given real file-backed H2 DB opened with AUTO_SERVER=TRUE;DB_CLOSE_DELAY=-1 - when compactNow runs - then compacts cleanly and remains readable")
    void testRealFileBackedCompactionAndInspectWithExpiredRows() throws Exception {
        Path dbBase = tempDir.resolve("compact-test");
        Path dbFile = tempDir.resolve("compact-test.mv.db");
        String autoServerUrl = "jdbc:h2:file:" + dbBase + ";AUTO_SERVER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection conn = DriverManager.getConnection(autoServerUrl);
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE probe (id INT PRIMARY KEY, body VARCHAR(1024))");
            stmt.execute("INSERT INTO probe VALUES (1, 'cycle6-compact-check')");
            assertThat(Files.exists(dbFile)).isTrue();
            assertThat(maintenanceService.compactNow(dbFile)).isTrue();
        }

        try (Connection reopened = DriverManager.getConnection(autoServerUrl);
             Statement stmt = reopened.createStatement();
             var rs = stmt.executeQuery("SELECT body FROM probe WHERE id = 1")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("cycle6-compact-check");
        }

        DatabaseHealthReport inspected = maintenanceService.inspectFileOnly(dbFile);
        assertThat(inspected.sizeBytes()).isGreaterThan(0L);
        assertThat(inspected.summary()).contains("Database file size:");

        DatabaseHealthReport jpaInspected = maintenanceService.inspect(dbFile, Duration.ofDays(7));
        assertThat(jpaInspected.sizeBytes()).isGreaterThan(0L);
        assertThat(jpaInspected.summary()).contains("expired payload(s)");
    }

    @Test
    @DisplayName("Given sanitized output exceeding decoder limit - when persisted and reloaded - then stores bounded payload and reloads cleanly")
    void testOversizedPayloadBeyondDecoderLimitIsBoundedInDb() {
        ProjectId projectId = ProjectId.fromCoordinate("github.com/test/cycle6-cap");
        TaskId taskId = TaskId.of("TASK-LOB-CAP");
        String huge = "B".repeat(PayloadCodec.DEFAULT_MAX_UNCOMPRESSED_BYTES + 256);
        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .projectId(projectId)
            .taskId(taskId)
            .newStatus(TaskStatus.VERIFYING)
            .phaseName("MAVEN_TEST")
            .timestamp(Instant.now())
            .build();

        persistenceService.recordStateChange(event, new SanitizedOutput(huge));

        StepAuditPayloadEntity stored = QuarkusTransaction.requiringNew().call(() ->
            StepAuditPayloadEntity.<StepAuditPayloadEntity>findAll().firstResult()
        );
        assertThat(stored.outputUncompressedBytes).isEqualTo(PayloadCodec.DEFAULT_MAX_UNCOMPRESSED_BYTES);

        TaskRun reloaded = persistenceService.findByProjectAndTask(projectId, taskId).orElseThrow();
        assertThat(reloaded.steps()).singleElement().satisfies(step ->
            assertThat(step.outputSummary()).hasSize(PayloadCodec.DEFAULT_MAX_UNCOMPRESSED_BYTES)
        );
    }
}
