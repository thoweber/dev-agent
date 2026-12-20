package guru.thomasweber.devagent.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.entity.DatabaseMaintenanceService;
import guru.thomasweber.devagent.model.DatabaseHealthReport;
import guru.thomasweber.devagent.model.DoctorCheckResult;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.workspace.OrphanWorktreePruner;
import guru.thomasweber.devagent.workspace.ToolchainDoctorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DoctorCommandTest {

    @TempDir
    Path tempDir;

    private String previousJdbcUrl;

    @BeforeEach
    void configureFileJdbcUrl() {
        previousJdbcUrl = System.getProperty("quarkus.datasource.jdbc.url");
        System.setProperty("quarkus.datasource.jdbc.url", "jdbc:h2:file:" + tempDir.resolve("agent.mv.db"));
    }

    @AfterEach
    void restoreJdbcUrl() {
        if (previousJdbcUrl == null) {
            System.clearProperty("quarkus.datasource.jdbc.url");
        } else {
            System.setProperty("quarkus.datasource.jdbc.url", previousJdbcUrl);
        }
    }

    @Test
    @DisplayName("Given healthy toolchain and no orphans - when doctor runs with --json - then uses DB-free inspectFileOnly and exits 0")
    void testHealthyJsonDryRunUsesFileOnlyInspection() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.ok("git", "git 2.47")));
        when(pruner.findOrphans(any())).thenReturn(List.of());
        when(maintenance.inspectFileOnly(any())).thenReturn(DatabaseHealthReport.builder()
            .dbPath(tempDir.resolve("agent.mv.db"))
            .sizeBytes(0L)
            .summary("Database file not created yet")
            .build());

        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, JacksonTestFixture.objectMapper());
        StringWriter out = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setOut(new PrintWriter(out));

        int exitCode = cli.execute("--dir=" + tempDir, "--json");

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("\"healthy\":true", "\"fixRequested\":false", "\"git\"");
        verify(maintenance).inspectFileOnly(any());
        verify(maintenance, never()).inspect(any(), any());
    }

    @Test
    @DisplayName("Given orphaned worktrees and --fix - when doctor runs - then runs toolchain, prune, and DB maintenance in order")
    void testFixModeRunsInOrder() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.ok("git", "git 2.47")));
        when(pruner.pruneOrphans(any())).thenReturn(List.of(TaskId.of("TASK-OLD")));
        when(maintenance.maintain(any(), eq(Duration.ofDays(14)), eq(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES)))
            .thenReturn(DatabaseHealthReport.builder()
                .dbPath(tempDir.resolve("agent.mv.db"))
                .sizeBytes(1024L)
                .deletedPayloadCount(3L)
                .summary("Pruned 3 expired payload(s)")
                .build());

        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, JacksonTestFixture.objectMapper());
        StringWriter out = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setOut(new PrintWriter(out));

        int exitCode = cli.execute("--dir=" + tempDir, "--fix", "--payload-retention-days=14");

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("HEALTHY", "Pruned 1 orphaned worktree(s): TASK-OLD", "Pruned 3 expired payload(s)");
        InOrder order = inOrder(toolchain, pruner, maintenance);
        order.verify(toolchain).checkToolchain(any());
        order.verify(pruner).pruneOrphans(any());
        order.verify(maintenance).maintain(any(), eq(Duration.ofDays(14)), eq(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES));
    }

    @Test
    @DisplayName("Given oversized DB - when doctor runs - then marks database check WARN")
    void testOversizedDatabaseMarksWarn() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.ok("git", "git 2.47")));
        when(pruner.findOrphans(any())).thenReturn(List.of());
        when(maintenance.inspectFileOnly(any())).thenReturn(DatabaseHealthReport.builder()
            .dbPath(tempDir.resolve("agent.mv.db"))
            .sizeBytes(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES + 1L)
            .status(DatabaseHealthReport.HealthStatus.WARN)
            .summary("Database file size: 100 MB — exceeds compaction threshold")
            .build());

        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, JacksonTestFixture.objectMapper());
        StringWriter out = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setOut(new PrintWriter(out));

        int exitCode = cli.execute("--dir=" + tempDir);

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("[WARN] database");
    }

    @Test
    @DisplayName("Given failing required toolchain check - when doctor runs - then exits 1 and reports UNHEALTHY")
    void testUnhealthyExitCode() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.fail("git", "missing")));
        when(pruner.findOrphans(any())).thenReturn(List.of(TaskId.of("TASK-ORPHAN")));
        when(maintenance.inspectFileOnly(any())).thenReturn(DatabaseHealthReport.builder()
            .dbPath(tempDir.resolve("agent.mv.db"))
            .summary("Database healthy")
            .build());

        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, JacksonTestFixture.objectMapper());
        StringWriter out = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setOut(new PrintWriter(out));

        int exitCode = cli.execute("--dir=" + tempDir);

        assertThat(exitCode).isEqualTo(1);
        assertThat(out.toString()).contains("UNHEALTHY", "[FAIL] git", "run with --fix");
    }

    @Test
    @DisplayName("Given negative retention days and failed compaction - when doctor --fix --json runs - then clamps retention to zero and marks fixApplied failed")
    void testNegativeRetentionDaysClampedAndFailedCompaction() throws Exception {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of());
        when(pruner.pruneOrphans(any())).thenReturn(List.of());
        when(maintenance.maintain(any(), eq(Duration.ZERO), eq(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES)))
            .thenReturn(DatabaseHealthReport.builder()
                .dbPath(tempDir.resolve("agent.mv.db"))
                .status(DatabaseHealthReport.HealthStatus.WARN)
                .error("locked")
                .summary("compaction failed: locked")
                .build());

        ObjectMapper mapper = JacksonTestFixture.objectMapper();
        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, mapper);
        StringWriter out = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setOut(new PrintWriter(out));

        int exitCode = cli.execute("--dir=" + tempDir, "--fix", "--json", "--payload-retention-days=-5");

        assertThat(exitCode).isZero();
        JsonNode json = mapper.readTree(out.toString());
        JsonNode dbCheck = json.get("checks").get(1);
        assertThat(dbCheck.get("status").asText()).isEqualTo("WARN");
        assertThat(dbCheck.get("fixApplied").asText()).isEqualTo("failed");
        assertThat(dbCheck.get("detail").asText()).contains("compaction failed");
        verify(maintenance).maintain(any(), eq(Duration.ZERO), eq(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES));
    }

    @Test
    @DisplayName("Given H2 JDBC URLs - when parsing database file path - then handles file URLs, variables, and non-file URLs")
    void testParseH2FilePath() {
        String home = System.getProperty("user.home", ".");
        assertThat(DoctorCommand.parseH2FilePath("jdbc:h2:file:${user.home}/.config/dev-agent/data/agent;AUTO_SERVER=TRUE"))
            .contains(Path.of(home, ".config", "dev-agent", "data", "agent.mv.db"));
        assertThat(DoctorCommand.parseH2FilePath("jdbc:h2:file:~/custom-agent;AUTO_SERVER=TRUE"))
            .contains(Path.of(home, "custom-agent.mv.db"));
        assertThat(DoctorCommand.parseH2FilePath("jdbc:h2:file:~;AUTO_SERVER=TRUE"))
            .contains(Path.of(home + ".mv.db"));
        assertThat(DoctorCommand.parseH2FilePath("jdbc:h2:file:/tmp/custom.mv.db;MODE=PostgreSQL"))
            .contains(Path.of("/tmp/custom.mv.db"));
        assertThat(DoctorCommand.parseH2FilePath("jdbc:h2:mem:dev_agent_test;DB_CLOSE_DELAY=-1")).isEmpty();
        assertThat(DoctorCommand.parseH2FilePath("jdbc:h2:file:;AUTO_SERVER=TRUE")).isEmpty();
    }

    @Test
    @DisplayName("Given JSON serialization error - when doctor --json runs - then logs error cleanly")
    void testJsonSerializationError() throws Exception {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of());
        when(pruner.pruneOrphans(any())).thenReturn(List.of());
        when(maintenance.maintain(any(), eq(Duration.ofDays(7)), eq(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES)))
            .thenReturn(DatabaseHealthReport.builder()
                .dbPath(tempDir.resolve("agent.mv.db"))
                .compacted(true)
                .summary("Compacted OK")
                .build());

        ObjectMapper failingMapper = mock(ObjectMapper.class);
        when(failingMapper.writeValueAsString(any()))
            .thenThrow(new JsonProcessingException("boom") {});

        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, failingMapper);
        StringWriter err = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setErr(new PrintWriter(err));

        int exitCode = cli.execute("--dir=" + tempDir, "--fix", "--json");
        assertThat(exitCode).isZero();
        assertThat(err.toString()).contains("Failed to serialize doctor report");
    }

    @Test
    @DisplayName("Given compacted fix report - when doctor runs in text mode - then prints HEALTHY and compacted summary")
    void testCompactedTextOutput() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of());
        when(pruner.pruneOrphans(any())).thenReturn(List.of());
        when(maintenance.maintain(any(), eq(Duration.ofDays(7)), eq(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES)))
            .thenReturn(DatabaseHealthReport.builder()
                .dbPath(tempDir.resolve("agent.mv.db"))
                .compacted(true)
                .summary("Compacted OK")
                .build());

        StringWriter runOut = new StringWriter();
        CommandLine runCli = new CommandLine(new DoctorCommand(toolchain, pruner, maintenance, JacksonTestFixture.objectMapper()));
        runCli.setOut(new PrintWriter(runOut));
        int exitCode = runCli.execute("--dir=" + tempDir, "--fix");
        assertThat(exitCode).isZero();
        assertThat(runOut.toString()).contains("HEALTHY", "Compacted OK");
    }

    @Test
    @DisplayName("Given quarkus.datasource.jdbc.url system property override - when resolving DB file - then returns configured file path")
    void testResolveConfiguredDbFileFromSystemProperty() {
        String customPath = tempDir.resolve("override-agent.mv.db").toString();
        String prev = System.getProperty("quarkus.datasource.jdbc.url");
        System.setProperty("quarkus.datasource.jdbc.url", "jdbc:h2:file:" + customPath + ";AUTO_SERVER=TRUE");
        try {
            assertThat(DoctorCommand.resolveConfiguredDbFile()).contains(Path.of(customPath));
            System.setProperty("quarkus.datasource.jdbc.url", "jdbc:h2:mem:dev_agent_test;DB_CLOSE_DELAY=-1");
            assertThat(DoctorCommand.resolveConfiguredDbFile()).isEmpty();
        } finally {
            if (prev == null) {
                System.clearProperty("quarkus.datasource.jdbc.url");
            } else {
                System.setProperty("quarkus.datasource.jdbc.url", prev);
            }
        }
    }

    @Test
    @DisplayName("Given worktree scan failure - when doctor dry-run executes - then exits 1 and reports worktree FAIL")
    void testWorktreeScanFailureExitsOne() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.ok("git", "git 2.47")));
        when(pruner.findOrphans(any())).thenThrow(new UncheckedIOException("scan failed", new IOException("denied")));

        System.setProperty("quarkus.datasource.jdbc.url", "jdbc:h2:mem:doctor_test");
        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, JacksonTestFixture.objectMapper());
        StringWriter out = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setOut(new PrintWriter(out));

        int exitCode = cli.execute("--dir=" + tempDir);

        assertThat(exitCode).isEqualTo(1);
        assertThat(out.toString())
            .contains("[FAIL] worktrees", "scan failed", "Skipping file maintenance for non-file datasource URL");
        verify(maintenance, never()).inspectFileOnly(any());
        verify(maintenance, never()).maintain(any(), any(), any(Long.class));
    }

    @Test
    @DisplayName("Given non-file datasource URL - when doctor --fix executes - then prunes expired payloads without file compaction")
    void testNonFileUrlFixPrunesWithoutCompaction() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.ok("git", "git 2.47")));
        when(pruner.pruneOrphans(any())).thenReturn(List.of());
        when(maintenance.pruneExpiredPayloads(Duration.ofDays(7))).thenReturn(2L);

        System.setProperty("quarkus.datasource.jdbc.url", "jdbc:h2:mem:doctor_test");
        StringWriter fixOut = new StringWriter();
        CommandLine fixCli = new CommandLine(new DoctorCommand(toolchain, pruner, maintenance, JacksonTestFixture.objectMapper()));
        fixCli.setOut(new PrintWriter(fixOut));
        int fixExit = fixCli.execute("--dir=" + tempDir, "--fix");

        assertThat(fixExit).isZero();
        assertThat(fixOut.toString())
            .contains("Pruned 2 expired payload(s)", "file compaction skipped for non-file datasource URL");
        verify(maintenance, never()).maintain(any(), any(), any(Long.class));
    }

    @Test
    @DisplayName("Given OrphanPruneException during doctor --fix - when executed - then preserves prunedWorktrees in JSON while reporting FAIL")
    void testOrphanPruneExceptionPreservesPrunedIds() throws Exception {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.ok("git", "git 2.47")));
        OrphanWorktreePruner.OrphanPruneException pruneEx = mock(OrphanWorktreePruner.OrphanPruneException.class);
        when(pruneEx.prunedWorktrees()).thenReturn(List.of(TaskId.of("TASK-PARTIAL")));
        when(pruneEx.getMessage()).thenReturn("git worktree prune failed: lock");
        when(pruner.pruneOrphans(any())).thenThrow(pruneEx);
        when(maintenance.maintain(any(), eq(Duration.ofDays(7)), eq(DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES)))
            .thenReturn(DatabaseHealthReport.builder()
                .dbPath(tempDir.resolve("agent.mv.db"))
                .summary("maintained")
                .build());

        ObjectMapper mapper = JacksonTestFixture.objectMapper();
        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, mapper);
        StringWriter out = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setOut(new PrintWriter(out));

        int exitCode = cli.execute("--dir=" + tempDir, "--fix", "--json");

        assertThat(exitCode).isEqualTo(1);
        JsonNode json = mapper.readTree(out.toString());
        assertThat(json.get("healthy").asBoolean()).isFalse();
        assertThat(json.get("prunedWorktrees")).hasSize(1);
        assertThat(json.get("prunedWorktrees").get(0).asText()).isEqualTo("TASK-PARTIAL");
    }
}
