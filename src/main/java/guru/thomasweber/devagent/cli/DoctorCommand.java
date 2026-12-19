package guru.thomasweber.devagent.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.entity.DatabaseMaintenanceService;
import guru.thomasweber.devagent.model.DatabaseHealthReport;
import guru.thomasweber.devagent.model.DoctorCheckResult;
import guru.thomasweber.devagent.model.DoctorReport;
import guru.thomasweber.devagent.workspace.OrphanWorktreePruner;
import guru.thomasweber.devagent.workspace.ToolchainDoctorService;
import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Operational self-diagnostics and optional hygiene repair command ({@code dev-agent doctor [--fix]}).
 */
@Dependent
@Unremovable
@Command(
    name = "doctor",
    description = "Audits toolchain readiness, orphaned worktrees, and H2 storage health",
    mixinStandardHelpOptions = true
)
public class DoctorCommand extends BaseAgentCommand implements Callable<Integer> {

    @Option(names = {"--fix"}, description = "Prune orphaned worktrees, tombstone expired payloads, and compact H2 if needed")
    private boolean fix;

    @Option(names = {"--json"}, description = "Output diagnostic report formatted as JSON")
    private boolean json;

    @Option(names = {"--payload-retention-days"}, description = "Retention window in days for compressed audit payloads", defaultValue = "7")
    private int payloadRetentionDays = 7;

    private final ToolchainDoctorService toolchainDoctor;
    private final OrphanWorktreePruner orphanPruner;
    private final DatabaseMaintenanceService databaseMaintenance;
    private final ObjectMapper objectMapper;

    @Inject
    public DoctorCommand(
        ToolchainDoctorService toolchainDoctor,
        OrphanWorktreePruner orphanPruner,
        DatabaseMaintenanceService databaseMaintenance,
        ObjectMapper objectMapper
    ) {
        this.toolchainDoctor = toolchainDoctor;
        this.orphanPruner = orphanPruner;
        this.databaseMaintenance = databaseMaintenance;
        this.objectMapper = objectMapper;
    }

    @Override
    public Integer call() {
        Path repoRoot = getWorkspaceContextResolver().resolveRepoRoot();
        List<DoctorCheckResult> checks = new ArrayList<>(toolchainDoctor.checkToolchain(repoRoot));

        List<String> orphans = fix ? orphanPruner.pruneOrphans(repoRoot) : orphanPruner.findOrphans(repoRoot);
        checks.add(buildWorktreeCheck(orphans, fix));

        Path dbFile = resolveDefaultDbFile();
        Duration retention = Duration.ofDays(Math.max(0, payloadRetentionDays));
        DatabaseHealthReport dbReport = fix
            ? databaseMaintenance.maintain(dbFile, retention, DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES)
            : databaseMaintenance.inspect(dbFile, retention);
        checks.add(DoctorCheckResult.builder()
            .name("database")
            .status(DoctorCheckResult.CheckStatus.OK)
            .detail(dbReport.summary())
            .fixApplied(fix ? "maintained" : "")
            .build());

        boolean healthy = checks.stream().noneMatch(check -> check.status() == DoctorCheckResult.CheckStatus.FAIL);
        DoctorReport report = DoctorReport.builder()
            .healthy(healthy)
            .fixRequested(fix)
            .checks(List.copyOf(checks))
            .prunedWorktrees(fix ? orphans : List.of())
            .build();

        render(report);
        return healthy ? 0 : 1;
    }

    @Override
    public void run() {
        call();
    }

    private DoctorCheckResult buildWorktreeCheck(List<String> orphans, boolean fixApplied) {
        if (orphans.isEmpty()) {
            return DoctorCheckResult.ok("worktrees", "No orphaned worktrees found");
        }
        if (fixApplied) {
            return DoctorCheckResult.builder()
                .name("worktrees")
                .status(DoctorCheckResult.CheckStatus.OK)
                .detail("Pruned " + orphans.size() + " orphaned worktree(s): " + String.join(", ", orphans))
                .fixApplied("pruned")
                .build();
        }
        return DoctorCheckResult.warn(
            "worktrees",
            "Found " + orphans.size() + " orphaned worktree(s): " + String.join(", ", orphans) + " (run with --fix)"
        );
    }

    private void render(DoctorReport report) {
        PrintWriter out = getOut();
        if (json) {
            try {
                out.println(objectMapper.writeValueAsString(report));
            } catch (JsonProcessingException ex) {
                getErr().println("[dev-agent] Failed to serialize doctor report: " + ex.getMessage());
            }
            return;
        }
        out.println("[dev-agent] Doctor diagnostics (" + (report.healthy() ? "HEALTHY" : "UNHEALTHY") + "):");
        for (DoctorCheckResult check : report.checks()) {
            out.printf("  [%s] %s: %s%n", check.status(), check.name(), check.detail());
        }
    }

    private static Path resolveDefaultDbFile() {
        String userHome = System.getProperty("user.home", ".");
        return Path.of(userHome, ".config", "dev-agent", "data", "agent.mv.db");
    }
}
