package guru.thomasweber.devagent.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.entity.DatabaseMaintenanceService;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskStateChangeEvent;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import guru.thomasweber.devagent.workspace.OrphanWorktreePruner;
import guru.thomasweber.devagent.workspace.SanitizedOutput;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.StateSocketService;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import guru.thomasweber.devagent.workspace.ToolchainDoctorService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class DoctorCommandIT {

    @Inject
    ToolchainDoctorService toolchainDoctor;

    @Inject
    OrphanWorktreePruner orphanPruner;

    @Inject
    DatabaseMaintenanceService databaseMaintenance;

    @Inject
    TaskPersistenceService persistenceService;

    @Inject
    StateSocketService stateSocketService;

    @Inject
    SubprocessExecutor subprocessExecutor;

    @Inject
    ObjectMapper objectMapper;

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given terminal orphaned worktree, resumable worktree, and expired payload - when running doctor dry-run then --fix - then prunes only terminal orphan and removes expired rows")
    void testDoctorDryRunAndFixEndToEnd() throws IOException {
        persistenceService.deleteAll();
        assertThat(subprocessExecutor.execute(List.of("git", "init"), tempDir, Duration.ofSeconds(10)).isSuccess()).isTrue();
        Path mvnw = Files.writeString(tempDir.resolve("mvnw"), "#!/bin/sh\necho 'Apache Maven 3.9.9'\n");
        mvnw.toFile().setExecutable(true);
        Path orphanDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-DOC-ORPHAN"));
        stateSocketService.writeHeartbeat(
            tempDir,
            WorktreeStateMother.builder("TASK-DOC-ORPHAN")
                .status(TaskStatus.FAILED)
                .pid(Pid.of(999_999_998L))
                .build()
        );
        Path resumableDir = Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-DOC-RESUME"));
        stateSocketService.writeHeartbeat(
            tempDir,
            WorktreeStateMother.builder("TASK-DOC-RESUME")
                .status(TaskStatus.VERIFYING)
                .pid(Pid.of(999_999_997L))
                .build()
        );

        String oversized = "DIAGNOSTIC LOG LINE ".repeat(260);
        persistenceService.recordStateChange(
            TaskStateChangeEvent.builder()
                .projectId(ProjectId.fromCoordinate("github.com/test/doctor-it"))
                .taskId(TaskId.of("TASK-DOC-1"))
                .newStatus(TaskStatus.COMPLETED)
                .phaseName("TEST")
                .timestamp(Instant.now().minus(10, ChronoUnit.DAYS))
                .build(),
            SanitizedOutput.of(oversized, new SecretRedactionFilter())
        );

        StringWriter dryOut = new StringWriter();
        CommandLine dryCli = new CommandLine(new DoctorCommand(toolchainDoctor, orphanPruner, databaseMaintenance, objectMapper));
        dryCli.setOut(new PrintWriter(dryOut));
        int dryExit = dryCli.execute("--dir=" + tempDir, "--json");
        assertThat(dryExit).isZero();
        JsonNode dryJson = objectMapper.readTree(dryOut.toString());
        assertThat(dryJson.get("healthy").asBoolean()).isTrue();
        assertThat(dryJson.get("fixRequested").asBoolean()).isFalse();
        assertThat(Files.exists(orphanDir)).isTrue();
        assertThat(Files.exists(resumableDir)).isTrue();
        assertThat(dryOut.toString()).contains("TASK-DOC-ORPHAN").doesNotContain("TASK-DOC-RESUME");

        StringWriter fixOut = new StringWriter();
        CommandLine fixCli = new CommandLine(new DoctorCommand(toolchainDoctor, orphanPruner, databaseMaintenance, objectMapper));
        fixCli.setOut(new PrintWriter(fixOut));
        int fixExit = fixCli.execute("--dir=" + tempDir, "--fix", "--json");
        assertThat(fixExit).isZero();
        JsonNode fixJson = objectMapper.readTree(fixOut.toString());
        assertThat(fixJson.get("prunedWorktrees")).hasSize(1);
        assertThat(fixJson.get("prunedWorktrees").get(0).asText()).isEqualTo("TASK-DOC-ORPHAN");
        assertThat(Files.exists(orphanDir)).isFalse();
        assertThat(Files.exists(resumableDir)).isTrue();
        assertThat(fixOut.toString()).contains("Pruned 1 expired payload(s)");
    }
}
