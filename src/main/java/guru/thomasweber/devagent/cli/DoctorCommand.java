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
import org.eclipse.microprofile.config.ConfigProvider;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.PrintWriter;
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

        List<String> orphans = fix ? orphanPruner.pruneOrphans(repoRoot) : orphanPruner.findOrphans(repoRoot);
        checks.add(buildWorktreeCheck(orphans, fix));

        Path dbFile = resolveConfiguredDbFile();
        Duration retention = Duration.ofDays(Math.max(0, payloadRetentionDays));
        DatabaseHealthReport dbReport = fix
            ? databaseMaintenance.maintain(dbFile, retention, DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES)
            : databaseMaintenance.inspectFileOnly(dbFile);
        checks.add(buildDatabaseCheck(dbReport, fix));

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
            return DoctorCheckResult.ok(WORKTREES_CHECK, "No orphaned worktrees found");
        }
        if (fixApplied) {
            return DoctorCheckResult.builder()
                .name(WORKTREES_CHECK)
                .status(DoctorCheckResult.CheckStatus.OK)
                .detail("Pruned " + orphans.size() + " orphaned worktree(s): " + String.join(", ", orphans))
                .fixApplied("pruned")
                .build();
        }
        return DoctorCheckResult.warn(
            WORKTREES_CHECK,
            "Found " + orphans.size() + " orphaned worktree(s): " + String.join(", ", orphans) + " (run with --fix)"
        );
    }

    private DoctorCheckResult buildDatabaseCheck(DatabaseHealthReport dbReport, boolean fixApplied) {
        boolean needsAttention = dbReport.sizeBytes() >= DatabaseMaintenanceService.COMPACTION_THRESHOLD_BYTES
            || dbReport.summary().contains("compaction failed");
        DoctorCheckResult.CheckStatus status = needsAttention
            ? DoctorCheckResult.CheckStatus.WARN
            : DoctorCheckResult.CheckStatus.OK;
        String fixLabel = "";
        if (fixApplied) {
            fixLabel = dbReport.compacted() ? "compacted" : "maintained";
        }
        return DoctorCheckResult.builder()
            .name("database")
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

    static Path resolveConfiguredDbFile() {
        try {
            Optional<String> jdbcUrl = ConfigProvider.getConfig()
                .getOptionalValue("quarkus.datasource.jdbc.url", String.class);
            if (jdbcUrl.isPresent()) {
                Optional<Path> parsed = parseH2FilePath(jdbcUrl.get());
                if (parsed.isPresent()) {
                    return parsed.get();
                }
            }
        } catch (RuntimeException _) {
            // MicroProfile Config unavailable in pure L1 unit tests
        }
        String userHome = System.getProperty("user.home", ".");
        return Path.of(userHome, ".config", "dev-agent", "data", "agent.mv.db");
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
        if (expanded.isBlank()) {
            return Optional.empty();
        }
        String fileName = expanded.endsWith(".mv.db") ? expanded : expanded + ".mv.db";
        return Optional.of(Path.of(fileName));
    }
}
