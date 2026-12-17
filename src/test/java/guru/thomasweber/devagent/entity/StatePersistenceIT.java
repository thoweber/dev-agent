package guru.thomasweber.devagent.entity;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStateChangeEvent;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.testutil.TaskRunMother;
import guru.thomasweber.devagent.workspace.ProjectIdResolver;
import guru.thomasweber.devagent.workspace.SanitizedOutput;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class StatePersistenceIT {

    @Inject
    ProjectIdResolver projectResolver;

    @BeforeEach
    void setUp() {
        QuarkusTransaction.requiringNew().run(() -> {
            StepAuditEntity.deleteAll();
            TaskRunEntity.deleteAll();
        });
    }

    @Test
    @DisplayName("Given tasks across multiple projects - when queried by project_id - then isolates data without cross-talk")
    void testMultiTenantIsolation() {
        QuarkusTransaction.requiringNew().run(() -> {
            // Clean up previous runs if any
            StepAuditEntity.deleteAll();
            TaskRunEntity.deleteAll();

            // Seed Project A task
            TaskRunEntity taskA = new TaskRunEntity();
            taskA.projectId = "thoweber/omnidepot";
            taskA.taskId = "TASK-001";
            taskA.status = TaskStatus.PLANNING;
            taskA.currentPhase = "PLANNING";
            taskA.createdAt = Instant.now();
            taskA.updatedAt = Instant.now();
            taskA.persist();

            // Seed Project B task
            TaskRunEntity taskB = new TaskRunEntity();
            taskB.projectId = "thoweber/store-front";
            taskB.taskId = "TASK-001"; // Same taskId, different projectId
            taskB.status = TaskStatus.GREEN_PATCH;
            taskB.currentPhase = "GREEN_PATCH";
            taskB.createdAt = Instant.now();
            taskB.updatedAt = Instant.now();
            taskB.persist();
        });

        // Verify Project A query
        TaskRunEntity retrievedA = QuarkusTransaction.requiringNew().call(() ->
            TaskRunEntity.findByProjectAndTask("thoweber/omnidepot", "TASK-001")
        );
        assertThat(retrievedA).isNotNull();
        assertThat(retrievedA.projectId).isEqualTo("thoweber/omnidepot");
        assertThat(retrievedA.status).isEqualTo(TaskStatus.PLANNING);

        // Verify Project B query
        TaskRunEntity retrievedB = QuarkusTransaction.requiringNew().call(() ->
            TaskRunEntity.findByProjectAndTask("thoweber/store-front", "TASK-001")
        );
        assertThat(retrievedB).isNotNull();
        assertThat(retrievedB.projectId).isEqualTo("thoweber/store-front");
        assertThat(retrievedB.status).isEqualTo(TaskStatus.GREEN_PATCH);

        // Verify count per project
        long countA = QuarkusTransaction.requiringNew().call(() ->
            TaskRunEntity.count("projectId", "thoweber/omnidepot")
        );
        assertThat(countA).isEqualTo(1);
    }

    @Inject
    Event<TaskStateChangeEvent> stateChangeEvent;

    @Inject
    WorkspaceContextResolver workspaceResolver;

    @Test
    @DisplayName("Given state change event - when fired - then updates H2 and projects Markdown journal")
    void testStateChangeEventProjectsMarkdown() throws Exception {
        ProjectId projId = ProjectId.fromCoordinate("thoweber/dev-agent");
        QuarkusTransaction.requiringNew().run(() -> {
            TaskRunEntity task = new TaskRunEntity();
            task.projectId = projId.idString();
            task.taskId = "TASK-PROJECTION-01";
            task.userStory = "Verify dual representation";
            task.status = TaskStatus.PLANNING;
            task.currentPhase = "PLANNING";
            task.createdAt = Instant.now();
            task.updatedAt = Instant.now();
            task.persist();
        });

        stateChangeEvent.fire(new TaskStateChangeEvent(
            projId,
            TaskId.of("TASK-PROJECTION-01"),
            TaskStatus.RED_TEST,
            "RED_TEST",
            "Added failing test with password=hunter2",
            Instant.now()
        ));

        TaskRunEntity updated = QuarkusTransaction.requiringNew().call(() -> {
            TaskRunEntity t = TaskRunEntity.findByProjectAndTask(projId.idString(), "TASK-PROJECTION-01");
            if (t != null && t.steps != null) {
                t.steps.size(); // initialize collection
            }
            return t;
        });
        assertThat(updated).isNotNull();
        assertThat(updated.status).isEqualTo(TaskStatus.RED_TEST);
        assertThat(updated.steps).isNotEmpty();
        assertThat(updated.steps.get(0).outputSummary)
            .doesNotContain("hunter2")
            .contains("***REDACTED_CREDENTIAL***");

        Path journalPath = workspaceResolver.resolveAgentsDir()
            .resolve("runs/TASK-PROJECTION-01.md");
        assertThat(journalPath).isRegularFile();
        String content = Files.readString(journalPath);
        assertThat(content).contains("TASK-PROJECTION-01")
            .contains("RED_TEST")
            .contains("Verify dual representation")
            .contains("Added failing test");

        // Clean up generated test run journal
        Files.deleteIfExists(journalPath);
    }

    @Inject
    TaskPersistenceService persistenceService;

    @Test
    @DisplayName("Given TaskPersistenceService - maps TaskRunEntity and StepAuditEntity to domain models")
    void testTaskPersistenceServiceDomainMapping() {
        QuarkusTransaction.requiringNew().run(() -> {
            StepAuditEntity.deleteAll();
            TaskRunEntity.deleteAll();

            TaskRunEntity task = new TaskRunEntity();
            task.projectId = ProjectId.fromCoordinate("map-org/map-repo").idString();
            task.taskId = "TASK-MAP-01";
            task.status = TaskStatus.PLANNING;
            task.currentPhase = "PLANNING";
            task.branchName = "feature/test";
            task.baseCommit = "sha123";
            task.pid = 42L;
            task.createdAt = Instant.now();
            task.updatedAt = Instant.now();
            task.persist();

            StepAuditEntity step = new StepAuditEntity();
            step.taskRun = task;
            step.toolName = "compile";
            step.durationMs = 100L;
            step.exitCode = 0;
            step.createdAt = Instant.now();
            step.setOutputSummary(new SanitizedOutput("Success"));
            step.persist();

            task.steps.add(step);
            task.persist();
        });

        TaskRun domain = persistenceService.findByProjectAndTask(
            ProjectId.fromCoordinate("map-org/map-repo"), TaskId.of("TASK-MAP-01")
        ).orElse(null);
        assertThat(domain).isNotNull();
        assertThat(domain.projectId()).isEqualTo(ProjectId.fromCoordinate("map-org/map-repo"));
        assertThat(domain.taskId()).isEqualTo(TaskId.of("TASK-MAP-01"));
        assertThat(domain.branch()).isEqualTo(BranchName.of("feature/test"));
        assertThat(domain.steps()).hasSize(1);
        assertThat(domain.steps().get(0).toolName()).isEqualTo("compile");
        assertThat(domain.steps().get(0).outputSummary()).isEqualTo("Success");
    }

    @Test
    @DisplayName("Given StepAuditEntity - when setOutputSummary called with SanitizedOutput - populates output safely")
    void testStepAuditEntityConsumesSanitizedOutput() {
        StepAuditEntity entity = new StepAuditEntity();
        SanitizedOutput input = new SanitizedOutput("git push");
        SanitizedOutput summary = new SanitizedOutput("Error: ***REDACTED_CREDENTIAL***");

        entity.setSanitizedInput(input);
        entity.setOutputSummary(summary);

        assertThat(entity.sanitizedInput).isEqualTo("git push");
        assertThat(entity.outputSummary).isEqualTo("Error: ***REDACTED_CREDENTIAL***");
    }

    @Test
    @DisplayName("Given TaskPersistenceService in live container - saves and deletes all entities")
    void testLiveContainerPersistenceOperations() {
        QuarkusTransaction.requiringNew().run(() -> {
            persistenceService.deleteAll();
            TaskRun taskRun = TaskRunMother.builder("TASK-SAVE-IT")
                .projectId(ProjectId.fromCoordinate("it-org/it-repo"))
                .status(TaskStatus.GREEN_PATCH)
                .currentPhase("GREEN_PATCH")
                .build();
            TaskRun saved = persistenceService.saveTask(taskRun);
            assertThat(saved).isNotNull();
            assertThat(saved.taskId()).isEqualTo(TaskId.of("TASK-SAVE-IT"));

            persistenceService.deleteAll();
        });
    }
}
