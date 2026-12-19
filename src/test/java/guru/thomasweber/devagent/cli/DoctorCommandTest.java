package guru.thomasweber.devagent.cli;

import guru.thomasweber.devagent.entity.DatabaseMaintenanceService;
import guru.thomasweber.devagent.model.DatabaseHealthReport;
import guru.thomasweber.devagent.model.DoctorCheckResult;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.workspace.OrphanWorktreePruner;
import guru.thomasweber.devagent.workspace.ToolchainDoctorService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import picocli.CommandLine;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DoctorCommandTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given healthy toolchain and no orphans - when doctor runs with --json - then exits 0 with valid JSON report")
    void testHealthyJsonDryRun() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.ok("git", "git 2.47")));
        when(pruner.findOrphans(any())).thenReturn(List.of());
        when(maintenance.inspect(any(), any())).thenReturn(DatabaseHealthReport.builder()
            .dbPath(tempDir.resolve("agent.mv.db"))
            .sizeBytes(0L)
            .summary("Database healthy")
            .build());

        DoctorCommand cmd = new DoctorCommand(toolchain, pruner, maintenance, JacksonTestFixture.objectMapper());
        StringWriter out = new StringWriter();
        CommandLine cli = new CommandLine(cmd);
        cli.setOut(new PrintWriter(out));

        int exitCode = cli.execute("--dir=" + tempDir, "--json");

        assertThat(exitCode).isZero();
        assertThat(out.toString()).contains("\"healthy\":true", "\"fixRequested\":false", "\"git\"");
    }

    @Test
    @DisplayName("Given orphaned worktrees and --fix - when doctor runs - then runs toolchain, prune, and DB maintenance in order")
    void testFixModeRunsInOrder() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.ok("git", "git 2.47")));
        when(pruner.pruneOrphans(any())).thenReturn(List.of("TASK-OLD"));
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
    @DisplayName("Given failing required toolchain check - when doctor runs - then exits 1 and reports UNHEALTHY")
    void testUnhealthyExitCode() {
        ToolchainDoctorService toolchain = mock(ToolchainDoctorService.class);
        OrphanWorktreePruner pruner = mock(OrphanWorktreePruner.class);
        DatabaseMaintenanceService maintenance = mock(DatabaseMaintenanceService.class);
        when(toolchain.checkToolchain(any())).thenReturn(List.of(DoctorCheckResult.fail("git", "missing")));
        when(pruner.findOrphans(any())).thenReturn(List.of("TASK-ORPHAN"));
        when(maintenance.inspect(any(), any())).thenReturn(DatabaseHealthReport.builder()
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
}
