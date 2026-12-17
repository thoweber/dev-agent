package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.StepAudit;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStateChangeEvent;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.StepAuditMother;
import guru.thomasweber.devagent.testutil.TaskRunMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import jakarta.enterprise.inject.Instance;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StateSyncServiceTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given valid TaskRun with full metadata - when projectToMarkdown called - then writes journal with all fields")
    void testProjectToMarkdownComplete() throws IOException {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();
        StateSyncService service = JacksonTestFixture.stateSyncService(workspace, secretFilter, null);

        StepAudit step1 = StepAuditMother.builder("mvn_test")
            .exitCode(0)
            .durationMs(500L)
            .outputSummary("Tests passed")
            .build();

        StepAudit step2 = StepAuditMother.builder("git_commit")
            .exitCode(1)
            .durationMs(120L)
            .outputSummary("")
            .build();

        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        TaskRun taskRun = TaskRunMother.builder("TASK-001")
            .projectId(orgRepo)
            .status(TaskStatus.GREEN_PATCH)
            .currentPhase("GREEN_PATCH")
            .branch(BranchName.of("feature/TASK-001-desc"))
            .baseCommit(CommitSha.of("abc1234"))
            .checkpointStash("stash@{0}")
            .pid(Pid.of(12345L))
            .retryCount(2)
            .userStory("User story text")
            .approvedPlanJson("{\"steps\":[\"step1\"]}")
            .updatedAt(Instant.parse("2026-10-25T12:00:00Z"))
            .steps(List.of(step1, step2))
            .build();

        service.projectToMarkdown(taskRun);

        Path journalFile = workspace.resolveAgentsDir().resolve("runs/TASK-001.md");
        assertThat(journalFile).isRegularFile();

        String markdown = Files.readString(journalFile);
        assertThat(markdown)
            .contains("task_id: \"TASK-001\"")
            .contains("project_id: \"" + orgRepo.idString() + "\"")
            .contains("status: \"GREEN_PATCH\"")
            .contains("branch: \"feature/TASK-001-desc\"")
            .contains("base_commit: \"abc1234\"")
            .contains("checkpoint_stash: \"stash@{0}\"")
            .contains("pid: 12345")
            .contains("retry_count: 2")
            .contains("User story text")
            .contains("{\"steps\":[\"step1\"]}")
            .contains("- [x] **mvn_test** (500ms): Tests passed")
            .contains("- [ ] **git_commit** (120ms):");

        Optional<MarkdownParserService.ParsedMarkdown> parsedOpt = service.readTaskJournal("TASK-001");
        assertThat(parsedOpt).isPresent();
        MarkdownParserService.ParsedMarkdown parsed = parsedOpt.get();
        assertThat(parsed.metadata().get("task_id")).containsExactly("TASK-001");
        assertThat(parsed.metadata().get("status")).containsExactly("GREEN_PATCH");
        assertThat(parsed.sections()).extracting(MarkdownParserService.DocumentSection::heading)
            .contains("User Story", "Approved Implementation Plan", "Step Execution History");

        // Non-existent task returns empty
        assertThat(service.readTaskJournal("TASK-DOES-NOT-EXIST")).isEmpty();
    }

    @Test
    @DisplayName("Given TaskRun with null optional fields - when projectToMarkdown called - then uses sensible fallbacks")
    void testProjectToMarkdownDefaults() throws IOException {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();
        StateSyncService service = JacksonTestFixture.stateSyncService(workspace, secretFilter, null);

        TaskRun taskRun = TaskRunMother.planning("org/repo", "TASK-002")
            .toBuilder()
            .updatedAt(Instant.EPOCH)
            .pid(Pid.NONE)
            .build();

        service.projectToMarkdown(taskRun);

        Path journalFile = workspace.resolveAgentsDir().resolve("runs/TASK-002.md");
        assertThat(journalFile).isRegularFile();

        String markdown = Files.readString(journalFile);
        assertThat(markdown)
            .contains("branch: \"feature/TASK-002\"")
            .contains("base_commit: \"HEAD\"")
            .contains("checkpoint_stash: \"none\"")
            .contains("pid: 0")
            .contains("updated_at: \"unknown\"")
            .contains("None specified")
            .contains("{}")
            .contains("- No steps executed yet.");

        TaskRun emptyStepsTask = taskRun.toBuilder().steps(Collections.emptyList()).build();
        service.projectToMarkdown(emptyStepsTask);
        markdown = Files.readString(journalFile);
        assertThat(markdown).contains("- No steps executed yet.");
    }

    @Test
    @DisplayName("Given secret credential in story - when projectToMarkdown called - then scrubs credentials")
    void testProjectToMarkdownScrubsSecrets() throws IOException {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();
        StateSyncService service = JacksonTestFixture.stateSyncService(workspace, secretFilter, null);

        TaskRun taskRun = TaskRunMother.planning("org/repo", "TASK-003")
            .toBuilder()
            .userStory("Connecting to API with key AIzaSy123456789012345678901234567890")
            .build();

        service.projectToMarkdown(taskRun);

        Path journalFile = workspace.resolveAgentsDir().resolve("runs/TASK-003.md");
        String markdown = Files.readString(journalFile);
        assertThat(markdown)
            .doesNotContain("AIzaSy123456789012345678901234567890")
            .contains("***REDACTED_CREDENTIAL***");
    }

    @Test
    @DisplayName("Given malicious taskId with path traversal - when projectToMarkdown called - then throws SecurityException")
    void testProjectToMarkdownRejectsPathTraversal() {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();
        StateSyncService service = JacksonTestFixture.stateSyncService(workspace, secretFilter, null);

        assertThatThrownBy(() -> TaskRunMother.planning("org/repo", "../../evil-task"))
            .isInstanceOf(SecurityException.class)
            .hasMessageContaining("Jailbreak attempt");
    }

    @Test
    @DisplayName("Given journal file is a symbolic link - when projectToMarkdown called - throws SecurityException and protects target")
    void testProjectToMarkdownRejectsSymbolicLink() throws IOException {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();
        StateSyncService service = JacksonTestFixture.stateSyncService(workspace, secretFilter, null);

        Path runsDir = workspace.resolveAgentsDir().resolve("runs");
        Files.createDirectories(runsDir);

        Path outsideTarget = tempDir.resolve("outside-target.txt");
        Files.writeString(outsideTarget, "original-content");

        Path symlinkJournal = runsDir.resolve("TASK-SYMLINK.md");
        Files.createSymbolicLink(symlinkJournal, outsideTarget);

        TaskRun taskRun = TaskRunMother.planning("org/repo", "TASK-SYMLINK");

        assertThatThrownBy(() -> service.projectToMarkdown(taskRun))
            .isInstanceOf(SecurityException.class)
            .hasMessageContaining("Symbolic links are forbidden");

        // Verify outside target was not overwritten
        assertThat(Files.readString(outsideTarget)).isEqualTo("original-content");
    }

    @Test
    @DisplayName("Given TaskStateChangeEvent - when onStateTransition called - invokes persistence and projects to markdown")
    void testOnStateTransition() throws IOException {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();

        TaskRun recordedRun = TaskRunMother.planning("org/repo", "TASK-SYNC-EVENT")
            .toBuilder()
            .userStory("Story")
            .build();

        TaskPersistenceService mockPersistence = new TaskPersistenceService() {
            @Override
            public TaskRun recordStateChange(TaskStateChangeEvent event, SanitizedOutput sanitizedSummary) {
                return recordedRun;
            }
        };

        StateSyncService service = JacksonTestFixture.stateSyncService(workspace, secretFilter, mockPersistence);

        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .taskId(TaskId.of("TASK-SYNC-EVENT"))
            .projectId(ProjectId.fromCoordinate("org/repo"))
            .newStatus(TaskStatus.PLANNING)
            .phaseName("PLANNING")
            .stepSummary("password=mySecret")
            .build();

        service.onStateTransition(event);

        Path journalFile = workspace.resolveAgentsDir().resolve("runs").resolve("TASK-SYNC-EVENT.md");
        assertThat(Files.exists(journalFile)).isTrue();
        assertThat(Files.readString(journalFile)).contains("task_id: \"TASK-SYNC-EVENT\"");
    }

    @Test
    @DisplayName("Given active transaction registry - schedules post-commit synchronization and runs callbacks")
    @SuppressWarnings("unchecked")
    void testScheduleMarkdownProjectionWithActiveTransaction() {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();

        TaskRun recordedRun = TaskRunMother.planning("org/repo", "TASK-TX-SYNC");

        TaskPersistenceService mockPersistence = new TaskPersistenceService() {
            @Override
            public TaskRun recordStateChange(TaskStateChangeEvent event, SanitizedOutput sanitizedSummary) {
                return recordedRun;
            }
        };

        Instance<TransactionSynchronizationRegistry> registryInstance = mock(Instance.class);
        TransactionSynchronizationRegistry registry = mock(TransactionSynchronizationRegistry.class);

        when(registryInstance.isResolvable()).thenReturn(true);
        when(registryInstance.get()).thenReturn(registry);
        when(registry.getTransactionStatus()).thenReturn(Status.STATUS_ACTIVE);

        StateSyncService service = new StateSyncService(
            workspace,
            secretFilter,
            mockPersistence,
            new MarkdownParserService(),
            registryInstance,
            JacksonTestFixture.stateSocketService(secretFilter)
        );

        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .taskId(TaskId.of("TASK-TX-SYNC"))
            .projectId(ProjectId.fromCoordinate("org/repo"))
            .newStatus(TaskStatus.PLANNING)
            .phaseName("PLANNING")
            .build();

        service.onStateTransition(event);

        Path journalFile = workspace.resolveAgentsDir().resolve("runs/TASK-TX-SYNC.md");
        assertThat(Files.exists(journalFile)).isFalse();

        ArgumentCaptor<Synchronization> captor = ArgumentCaptor.forClass(Synchronization.class);
        verify(registry).registerInterposedSynchronization(captor.capture());

        Synchronization synchronization = captor.getValue();
        synchronization.beforeCompletion(); // no-op test

        synchronization.afterCompletion(Status.STATUS_ROLLEDBACK);
        assertThat(Files.exists(journalFile)).isFalse();

        synchronization.afterCompletion(Status.STATUS_COMMITTED);
        assertThat(Files.exists(journalFile)).isTrue();
    }

    @Test
    @DisplayName("Given transaction registry inactive or throwing - projects markdown immediately")
    @SuppressWarnings("unchecked")
    void testScheduleMarkdownProjectionWithInactiveOrFailingRegistry() {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();

        TaskRun recordedRun = TaskRunMother.planning("org/repo", "TASK-TX-INACTIVE");

        TaskPersistenceService mockPersistence = new TaskPersistenceService() {
            @Override
            public TaskRun recordStateChange(TaskStateChangeEvent event, SanitizedOutput sanitizedSummary) {
                return recordedRun;
            }
        };

        Instance<TransactionSynchronizationRegistry> registryInstance = mock(Instance.class);
        TransactionSynchronizationRegistry registry = mock(TransactionSynchronizationRegistry.class);

        when(registryInstance.isResolvable()).thenReturn(true);
        when(registryInstance.get()).thenReturn(registry);
        when(registry.getTransactionStatus()).thenReturn(Status.STATUS_NO_TRANSACTION);

        StateSyncService service = new StateSyncService(
            workspace,
            secretFilter,
            mockPersistence,
            new MarkdownParserService(),
            registryInstance,
            JacksonTestFixture.stateSocketService(secretFilter)
        );

        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .taskId(TaskId.of("TASK-TX-INACTIVE"))
            .projectId(ProjectId.fromCoordinate("org/repo"))
            .newStatus(TaskStatus.PLANNING)
            .phaseName("PLANNING")
            .build();

        service.onStateTransition(event);

        Path journalFile = workspace.resolveAgentsDir().resolve("runs/TASK-TX-INACTIVE.md");
        assertThat(Files.exists(journalFile)).isTrue();

        // Test exception branch
        when(registry.getTransactionStatus()).thenThrow(new RuntimeException("Simulated registry error"));
        TaskRun recordedRun2 = recordedRun.toBuilder().taskId(TaskId.of("TASK-TX-FAIL")).build();
        TaskPersistenceService mockPersistence2 = new TaskPersistenceService() {
            @Override
            public TaskRun recordStateChange(TaskStateChangeEvent event, SanitizedOutput sanitizedSummary) {
                return recordedRun2;
            }
        };

        StateSyncService service2 = new StateSyncService(
            workspace,
            secretFilter,
            mockPersistence2,
            new MarkdownParserService(),
            registryInstance,
            JacksonTestFixture.stateSocketService(secretFilter)
        );
        service2.onStateTransition(event.toBuilder().taskId(TaskId.of("TASK-TX-FAIL")).build());
        Path journalFile2 = workspace.resolveAgentsDir().resolve("runs/TASK-TX-FAIL.md");
        assertThat(Files.exists(journalFile2)).isTrue();
    }

    @Test
    @DisplayName("Given null persistence result or null taskId - handles safely")
    void testEdgeCasesAndNullValidation() {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();

        // Test registryInstance not resolvable branch
        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .taskId(TaskId.of("TASK-UNRESOLVABLE"))
            .projectId(ProjectId.fromCoordinate("org/repo"))
            .newStatus(TaskStatus.PLANNING)
            .phaseName("PLANNING")
            .stepSummary("") // blank summary
            .build();
        Instance<TransactionSynchronizationRegistry> unresolvableRegistry = mock(Instance.class);
        when(unresolvableRegistry.isResolvable()).thenReturn(false);
        TaskRun recordedRun = TaskRunMother.planning("TASK-UNRESOLVABLE");
        TaskPersistenceService mockPersist = new TaskPersistenceService() {
            @Override
            public TaskRun recordStateChange(TaskStateChangeEvent event, SanitizedOutput sanitizedSummary) {
                return recordedRun;
            }
        };
        StateSyncService unresolvableService = new StateSyncService(
            workspace,
            secretFilter,
            mockPersist,
            new MarkdownParserService(),
            unresolvableRegistry,
            JacksonTestFixture.stateSocketService(secretFilter)
        );
        unresolvableService.onStateTransition(event.toBuilder().taskId(TaskId.of("TASK-UNRESOLVABLE")).stepSummary("   ").build());
        assertThat(Files.exists(workspace.resolveAgentsDir().resolve("runs/TASK-UNRESOLVABLE.md"))).isTrue();

        assertThatThrownBy(() -> TaskRunMother.builder("../escape").build())
            .isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given existing task worktree - when projectToMarkdown called - then mirrors state transition to state.json")
    void testProjectToMarkdownMirrorsStateJsonWhenWorktreeExists() throws IOException {
        WorkspaceContextResolver workspace = new WorkspaceContextResolver(tempDir);
        SecretRedactionFilter secretFilter = new SecretRedactionFilter();
        StateSocketService socketService = JacksonTestFixture.stateSocketService(secretFilter);
        StateSyncService service = new StateSyncService(
            workspace, secretFilter, mock(TaskPersistenceService.class), new MarkdownParserService(), socketService
        );

        Instant originalStartedAt = Instant.parse("2026-10-25T09:15:30Z");
        Files.createDirectories(tempDir.resolve(".git/dev-agent-worktrees/TASK-SOCK-1"));
        socketService.writeHeartbeat(
            tempDir,
            WorktreeStateMother.active("TASK-SOCK-1", 777L).toBuilder()
                .pidStartedAt(originalStartedAt)
                .build()
        );
        TaskRun unchangedPidRun = TaskRunMother.active("org/repo", "TASK-SOCK-1", 777L)
            .toBuilder()
            .userStory("Implement socket sync")
            .build();
        service.projectToMarkdown(unchangedPidRun);
        assertThat(socketService.readState(tempDir, "TASK-SOCK-1"))
            .isPresent()
            .get()
            .extracting(WorktreeState::pidStartedAt)
            .isEqualTo(originalStartedAt);

        TaskRun taskRun = TaskRunMother.active("org/repo", "TASK-SOCK-1", ProcessHandle.current().pid())
            .toBuilder()
            .userStory("Implement socket sync")
            .build();

        service.projectToMarkdown(taskRun);

        Optional<WorktreeState> socketState = socketService.readState(tempDir, "TASK-SOCK-1");
        assertThat(socketState).isPresent();
        assertThat(socketState.get().status()).isEqualTo(TaskStatus.GREEN_PATCH);
        assertThat(socketState.get().pid()).isEqualTo(Pid.of(ProcessHandle.current().pid()));
        assertThat(socketState.get().pidStartedAt())
            .isEqualTo(ProcessHandle.current().info().startInstant().orElse(Instant.EPOCH));
        assertThat(socketState.get().modelCost().tokens()).isEqualTo(1200L);
    }
}
