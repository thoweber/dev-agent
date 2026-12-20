package guru.thomasweber.devagent.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.entity.DatabaseMaintenanceService;
import guru.thomasweber.devagent.model.DatabaseHealthReport;
import guru.thomasweber.devagent.model.DoctorCheckResult;
import guru.thomasweber.devagent.model.DoctorReport;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.workspace.OrphanWorktreePruner;
import guru.thomasweber.devagent.workspace.ToolchainDoctorService;
import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.ConfigProvider;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Operational self-diagnostics and optional hygiene repair command ({@code dev-agent doctor [--fix]}).
 * Without {@code --fix}, database inspection is strictly filesystem-only so the fast path never
 * initializes Hibernate/JPA/JTA (ADR-001, ADR-006).
 */
@Dependent
@Unremovable
@Command(
    name = "doctor",
    description = "Audits toolchain readiness, orphaned worktrees, and H2 storage health",
    mixinStandardHelpOptions = true
)
public class DoctorCommand extends BaseAgentCommand implements Callable<Integer> {

    private static final String JDBC_FILE_PREFIX = "jdbc:h2:file:";
    private static final String WORKTREES_CHECK = "worktrees";
    private static final String DATABASE_CHECK = "database";

    @Option(names = {"--fix"}, description = "Prune terminal orphaned worktrees, tombstone expired payloads, and compact H2 if needed")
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

        List<TaskId> prunedWorktrees = List.of();
        try {
            List<TaskId> orphans = fix ? orphanPruner.pruneOrphans(repoRoot) : orphanPruner.findOrphans(repoRoot);
            prunedWorktrees = fix ? orphans : List.of();
            checks.add(buildWorktreeCheck(orphans, fix));
        } catch (OrphanWorktreePruner.OrphanPruneException ex) {
            prunedWorktrees = ex.prunedWorktrees();
            checks.add(DoctorCheckResult.fail(WORKTREES_CHECK, "Worktree check failed: " + ex.getMessage()));
        } catch (UncheckedIOException | IllegalStateException ex) {
            checks.add(DoctorCheckResult.fail(WORKTREES_CHECK, "Worktree check failed: " + ex.getMessage()));
        }

        Optional<Path> dbFileOpt = resolveConfiguredDbFile();
        Duration retention = Duration.ofDays(Math.max(0, payloadRetentionDays));
        if (dbFileOpt.isEmpty()) {
            checks.add(handleNonFileDatabaseCheck(fix, retention));
        } else {
            Path dbFile = dbFileOpt.get();
            DatabaseHealthReport dbReport = fix
                ? databaseMaintenance.maintain(dbFile, retention, DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES)
                : databaseMaintenance.inspectFileOnly(dbFile);
            checks.add(buildDatabaseCheck(dbReport, fix));
        }

        boolean healthy = checks.stream().noneMatch(check -> check.status() == DoctorCheckResult.CheckStatus.FAIL);
        DoctorReport report = DoctorReport.builder()
            .healthy(healthy)
            .fixRequested(fix)
            .checks(List.copyOf(checks))
            .prunedWorktrees(prunedWorktrees)
            .build();

        render(report);
        return healthy ? 0 : 1;
    }

    @Override
    public void run() {
        call();
    }

    private DoctorCheckResult buildWorktreeCheck(List<TaskId> orphans, boolean fixApplied) {
        if (orphans.isEmpty()) {
            return DoctorCheckResult.ok(WORKTREES_CHECK, "No orphaned worktrees found");
        }
        String joined = String.join(", ", orphans.stream().map(TaskId::value).toList());
        if (fixApplied) {
            return DoctorCheckResult.builder()
                .name(WORKTREES_CHECK)
                .status(DoctorCheckResult.CheckStatus.OK)
                .detail("Pruned " + orphans.size() + " orphaned worktree(s): " + joined)
                .fixApplied("pruned")
                .build();
        }
        return DoctorCheckResult.warn(
            WORKTREES_CHECK,
            "Found " + orphans.size() + " orphaned worktree(s): " + joined + " (run with --fix)"
        );
    }

    private DoctorCheckResult handleNonFileDatabaseCheck(boolean fixApplied, Duration retention) {
        if (!fixApplied) {
            return DoctorCheckResult.ok(DATABASE_CHECK, "Skipping file maintenance for non-file datasource URL");
        }
        long deleted = databaseMaintenance.pruneExpiredPayloads(retention);
        return DoctorCheckResult.builder()
            .name(DATABASE_CHECK)
            .status(DoctorCheckResult.CheckStatus.OK)
            .detail("Pruned " + deleted + " expired payload(s) (file compaction skipped for non-file datasource URL)")
            .fixApplied("pruned")
            .build();
    }

    private DoctorCheckResult buildDatabaseCheck(DatabaseHealthReport dbReport, boolean fixApplied) {
        DoctorCheckResult.CheckStatus status = dbReport.status() == DatabaseHealthReport.HealthStatus.WARN
            ? DoctorCheckResult.CheckStatus.WARN
            : DoctorCheckResult.CheckStatus.OK;
        String fixLabel = "";
        if (fixApplied) {
            if (dbReport.compacted()) {
                fixLabel = "compacted";
            } else if (!dbReport.error().isBlank()) {
                fixLabel = "failed";
            } else {
                fixLabel = "maintained";
            }
        }
        return DoctorCheckResult.builder()
            .name(DATABASE_CHECK)
            .status(status)
            .detail(dbReport.summary())
            .fixApplied(fixLabel)
            .build();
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

    static Optional<Path> resolveConfiguredDbFile() {
        try {
            Optional<String> jdbcUrl = ConfigProvider.getConfig()
                .getOptionalValue("quarkus.datasource.jdbc.url", String.class);
            if (jdbcUrl.isPresent()) {
                return parseH2FilePath(jdbcUrl.get());
            }
        } catch (RuntimeException _) {
            // MicroProfile Config unavailable in pure L1 unit tests
        }
        String userHome = System.getProperty("user.home", ".");
        return Optional.of(Path.of(userHome, ".config", "dev-agent", "data", "agent.mv.db"));
    }

    static Optional<Path> parseH2FilePath(String jdbcUrl) {
        if (!jdbcUrl.startsWith(JDBC_FILE_PREFIX)) {
            return Optional.empty();
        }
        String remainder = jdbcUrl.substring(JDBC_FILE_PREFIX.length());
        int semi = remainder.indexOf(';');
        String rawPath = semi >= 0 ? remainder.substring(0, semi) : remainder;
        String userHome = System.getProperty("user.home", ".");
        String expanded = rawPath.replace("${user.home}", userHome);
        if (expanded.startsWith("~/")) {
            expanded = userHome + expanded.substring(1);
        } else if ("~".equals(expanded)) {
            expanded = userHome;
        }
        if (expanded.isBlank()) {
            return Optional.empty();
        }
        String fileName = expanded.endsWith(".mv.db") ? expanded : expanded + ".mv.db";
        return Optional.of(Path.of(fileName));
    }
}
