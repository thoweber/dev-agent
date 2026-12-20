package guru.thomasweber.devagent.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStateChangeEvent;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.testutil.TaskRunMother;
import guru.thomasweber.devagent.workspace.SanitizedOutput;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;

class TaskPersistenceServiceTest {

    private final TaskPersistenceService service = new TaskPersistenceService();

    @Test
    @DisplayName("Given blank projectId in TaskRunEntity - toDomain falls back to unknown ProjectId")
    void testToDomainBlankProjectId() {
        TaskRunEntity entity = new TaskRunEntity();
        entity.id = 101L;
        entity.projectId = "  ";
        entity.taskId = "TASK-BLANK-PROJ";
        entity.status = TaskStatus.PLANNING;
        entity.currentPhase = "PLANNING";

        TaskRun domain = service.toDomain(entity);

        assertThat(domain.projectId()).isEqualTo(ProjectId.fromCoordinate("unknown"));
        assertThat(domain.taskId()).isEqualTo(TaskId.of("TASK-BLANK-PROJ"));
        assertThat(domain.baseCommit()).isEmpty();
    }

    @Test
    @DisplayName("Given TaskRunEntity with steps - toDomain maps all domain fields correctly")
    void testToDomainMapping() {
        TaskRunEntity entity = new TaskRunEntity();
        entity.id = 100L;
        entity.projectId = "org/repo";
        entity.taskId = "TASK-ENTITY-1";
        entity.status = TaskStatus.GREEN_PATCH;
        entity.currentPhase = "GREEN_PATCH";
        entity.branchName = "feature/TASK-ENTITY-1";
        entity.baseCommit = "c0ffee";
        entity.checkpointStash = "stash@{1}";
        entity.pid = 4242L;
        entity.retryCount = 1;
        entity.createdAt = Instant.parse("2026-10-25T10:00:00Z");
        entity.updatedAt = Instant.parse("2026-10-25T10:05:00Z");
        entity.userStory = "User story";
        entity.approvedPlanJson = "{}";

        StepAuditEntity step = new StepAuditEntity();
        step.id = 500L;
        step.toolName = "mvn_test";
        step.sanitizedInput = "mvn test";
        step.outputSummary = "BUILD SUCCESS";
        step.durationMs = 250L;
        step.exitCode = 0;
        step.createdAt = Instant.parse("2026-10-25T10:02:00Z");

        entity.steps = List.of(step);

        TaskRun domain = service.toDomain(entity);

        assertThat(domain).isNotNull();
        assertThat(domain.id()).isEqualTo(100L);
        assertThat(domain.projectId()).isEqualTo(ProjectId.fromCoordinate("org/repo"));
        assertThat(domain.taskId()).isEqualTo(TaskId.of("TASK-ENTITY-1"));
        assertThat(domain.status()).isEqualTo(TaskStatus.GREEN_PATCH);
        assertThat(domain.currentPhase()).isEqualTo("GREEN_PATCH");
        assertThat(domain.branch()).isEqualTo(BranchName.of("feature/TASK-ENTITY-1"));
        assertThat(domain.baseCommit()).contains(CommitSha.of("c0ffee"));
        assertThat(domain.checkpointStash()).isEqualTo("stash@{1}");
        assertThat(domain.pid()).isEqualTo(Pid.of(4242L));
        assertThat(domain.retryCount()).isEqualTo(1);
        assertThat(domain.userStory()).isEqualTo("User story");
        assertThat(domain.approvedPlanJson()).isEqualTo("{}");

        assertThat(domain.steps()).hasSize(1);
        assertThat(domain.steps().getFirst().toolName()).isEqualTo("mvn_test");
        assertThat(domain.steps().getFirst().sanitizedInput()).isEqualTo("mvn test");
        assertThat(domain.steps().getFirst().outputSummary()).isEqualTo("BUILD SUCCESS");
    }

    @Test
    @DisplayName("Given uninitialized Panache runtime - methods gracefully catch IllegalStateException and return defaults")
    void testPanacheUninitializedGracefulDefaults() {
        ProjectId projectId = ProjectId.fromCoordinate("github.com/org/repo");

        Optional<TaskRun> opt = service.findByProjectAndTask(projectId, TaskId.of("TASK-1"));
        assertThat(opt).isEmpty();

        List<TaskRun> candidates = service.findActiveCandidates(projectId);
        assertThat(candidates).isEmpty();

        long count = service.countByProject(projectId);
        assertThat(count).isZero();
    }

    @Test
    @DisplayName("Given StepAuditEntity and MetricLogEntity - verifies properties and sanitization sinks")
    void testEntityPropertyAccess() {
        StepAuditEntity step = new StepAuditEntity();
        assertThatThrownBy(() -> step.setSanitizedInput(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> step.setOutputSummary(null)).isInstanceOf(NullPointerException.class);
        step.setSanitizedInput(SanitizedOutput.empty());
        step.setOutputSummary(SanitizedOutput.empty());
        assertThat(step.sanitizedInput).isEmpty();
        assertThat(step.outputSummary).isEmpty();

        SecretRedactionFilter filter = new SecretRedactionFilter();
        step.setSanitizedInput(filter.sanitize("git push password=mySecret123"));
        step.setOutputSummary(filter.sanitize("Auth failure"));

        assertThat(step.sanitizedInput).contains("***REDACTED_CREDENTIAL***");
        assertThat(step.outputSummary).isEqualTo("Auth failure");

        MetricLogEntity metric = new MetricLogEntity();
        metric.id = 1L;
        metric.taskRunId = 10L;
        metric.phaseName = "PLANNING";
        metric.modelName = "gemini-2.5-flash";
        metric.promptTokens = 100;
        metric.completionTokens = 50;
        metric.costUsd = BigDecimal.valueOf(0.001);
        metric.cacheHit = true;
        metric.retrievedAdrs = "ADR-001";

        assertThat(metric.id).isEqualTo(1L);
        assertThat(metric.phaseName).isEqualTo("PLANNING");
        assertThat(metric.costUsd).isEqualByComparingTo("0.001");
    }

    @Test
    @DisplayName("Given active Panache queries - findByProjectAndTask returns mapped entity")
    void testPanacheQueryMethods() {
        TaskRunEntity entity = new TaskRunEntity();
        entity.id = 1L;
        entity.projectId = "org/repo";
        entity.taskId = "TASK-1";
        entity.status = TaskStatus.PLANNING;
        entity.currentPhase = "PLANNING";
        entity.createdAt = Instant.now();
        entity.updatedAt = Instant.now();

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask("org/repo", "TASK-1"))
                .thenReturn(entity);

            ProjectId otherProjectId = ProjectId.fromCoordinate("github.com/org/repo");
            assertThat(service.findByProjectAndTask(ProjectId.fromCoordinate("org/repo"), TaskId.of("TASK-1"))).isEmpty();
            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(ProjectId.fromCoordinate("org/repo").idString(), "TASK-1"))
                .thenReturn(entity);
            assertThat(service.findByProjectAndTask(ProjectId.fromCoordinate("org/repo"), TaskId.of("TASK-1"))).isPresent();
            assertThat(service.findByProjectAndTask(otherProjectId, TaskId.of("TASK-1"))).isEmpty(); // different coordinate
        }
    }

    @Test
    @DisplayName("Given recordStateChange with new and existing entities - persists changes and audit steps")
    void testRecordStateChange() {
        Instant now = Instant.parse("2026-10-25T12:00:00Z");
        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .projectId(orgRepo)
            .taskId(TaskId.of("TASK-1"))
            .newStatus(TaskStatus.RED_TEST)
            .phaseName("RED_TEST")
            .stepSummary("Red test phase started")
            .timestamp(now)
            .build();

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            // Case 1: Entity does not exist yet (new entity)
            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-1"))
                .thenReturn(null);

            SanitizedOutput summary = new SanitizedOutput("Sanitized summary text");
            TaskRun created = service.recordStateChange(event, summary);

            assertThat(created).isNotNull();
            assertThat(created.projectId()).isEqualTo(ProjectId.fromCoordinate("org/repo"));
            assertThat(created.taskId()).isEqualTo(TaskId.of("TASK-1"));
            assertThat(created.status()).isEqualTo(TaskStatus.RED_TEST);
            assertThat(created.currentPhase()).isEqualTo("RED_TEST");
            assertThat(created.steps()).hasSize(1);
            assertThat(created.steps().getFirst().outputSummary()).isEqualTo("Sanitized summary text");
        }

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            // Case 2: Entity already exists with null steps and blank summary
            TaskRunEntity existing = new TaskRunEntity();
            existing.id = 2L;
            existing.projectId = "org/repo";
            existing.taskId = "TASK-1";
            existing.status = TaskStatus.PLANNING;
            existing.currentPhase = "PLANNING";
            existing.createdAt = now;
            existing.updatedAt = now;
            existing.steps = null;

            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-1"))
                .thenReturn(existing);

            TaskRun updated = service.recordStateChange(event, new SanitizedOutput("   "));
            assertThat(updated).isNotNull();
            assertThat(updated.id()).isEqualTo(2L);
            assertThat(updated.steps()).isEmpty();
        }

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            // Case 3: Entity already exists with null steps and valid summary
            TaskRunEntity existing = new TaskRunEntity();
            existing.id = 3L;
            existing.projectId = "org/repo";
            existing.taskId = "TASK-1";
            existing.steps = null;

            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-1"))
                .thenReturn(existing);

            TaskRun updated = service.recordStateChange(event, new SanitizedOutput("Valid step summary"));
            assertThat(updated).isNotNull();
            assertThat(updated.steps()).hasSize(1);
        }
    }

    @Test
    @DisplayName("Given saveTask with new and existing domain objects - handles timestamps and persists")
    void testSaveTask() {
        Instant now = Instant.parse("2026-10-25T14:00:00Z");
        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        TaskRun domainWithTimestamps = TaskRunMother.builder("TASK-2")
            .projectId(orgRepo)
            .status(TaskStatus.GREEN_PATCH)
            .currentPhase("GREEN")
            .branch(BranchName.of("feature/TASK-2"))
            .baseCommit(CommitSha.of("abc1234"))
            .checkpointStash("stash@{0}")
            .pid(Pid.of(9999L))
            .retryCount(2)
            .createdAt(now)
            .updatedAt(now)
            .userStory("Story")
            .approvedPlanJson("{\"plan\":true}")
            .build();

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            // Case 1: Entity does not exist yet (create new)
            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-2"))
                .thenReturn(null);

            TaskRun saved = service.saveTask(domainWithTimestamps);
            assertThat(saved).isNotNull();
            assertThat(saved.projectId()).isEqualTo(orgRepo);
            assertThat(saved.taskId()).isEqualTo(TaskId.of("TASK-2"));
            assertThat(saved.status()).isEqualTo(TaskStatus.GREEN_PATCH);
            assertThat(saved.branch()).isEqualTo(BranchName.of("feature/TASK-2"));

            // Also verify persistence with defaulted Instant.EPOCH timestamps
            TaskRun domainWithoutCreated = domainWithTimestamps.toBuilder().createdAt(Instant.EPOCH).build();
            TaskRun savedWithoutCreated = service.saveTask(domainWithoutCreated);
            assertThat(savedWithoutCreated.createdAt()).isNotNull();
        }

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            // Case 2: Existing entity updated from completed domain model
            TaskRunEntity existing = new TaskRunEntity();
            existing.id = 15L;
            existing.projectId = orgRepo.idString();
            existing.taskId = "TASK-2";
            existing.createdAt = now;

            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-2"))
                .thenReturn(existing);

            TaskRun domainWithoutTimestamps = TaskRunMother.completed(orgRepo, "TASK-2");

            TaskRun savedExisting = service.saveTask(domainWithoutTimestamps);
            assertThat(savedExisting).isNotNull();
            assertThat(savedExisting.id()).isEqualTo(15L);
            assertThat(savedExisting.status()).isEqualTo(TaskStatus.COMPLETED);
            assertThat(savedExisting.createdAt()).isNotNull();
            assertThat(savedExisting.updatedAt()).isNotNull();
        }
    }

    @Test
    @DisplayName("Given uninitialized entity findByProjectAndTask - recordStateChange and saveTask fall back cleanly")
    void testRecordStateChangeAndSaveTaskPanacheExceptions() {
        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .projectId(orgRepo)
            .taskId(TaskId.of("TASK-EX"))
            .newStatus(TaskStatus.RED_TEST)
            .phaseName("RED_TEST")
            .build();

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-EX"))
                .thenThrow(new IllegalStateException("Uninitialized Arc"));

            TaskRun run = service.recordStateChange(event, SanitizedOutput.empty());
            assertThat(run).isNotNull();
            assertThat(run.taskId()).isEqualTo(TaskId.of("TASK-EX"));
        }

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-EX"))
                .thenThrow(new IllegalStateException("Uninitialized Arc"));

            TaskRun taskToSave = TaskRunMother.builder("TASK-EX").projectId(orgRepo).build();
            TaskRun saved = service.saveTask(taskToSave);
            assertThat(saved).isNotNull();
            assertThat(saved.taskId()).isEqualTo(TaskId.of("TASK-EX"));
        }
    }

    @Test
    @DisplayName("Given active candidate entities - findActiveCandidates maps summary without initializing lazy steps collection")
    void testFindActiveCandidatesSkipsLazySteps() {
        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        TaskRunEntity candidate = new TaskRunEntity();
        candidate.id = 42L;
        candidate.projectId = orgRepo.idString();
        candidate.taskId = "TASK-LAZY-SAFE";
        candidate.status = TaskStatus.GREEN_PATCH;
        candidate.currentPhase = "GREEN_PATCH";
        candidate.version = 3L;
        candidate.steps = mock(List.class);

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            mockedTask.when(() -> TaskRunEntity.findActiveByProject(orgRepo.idString()))
                .thenReturn(List.of(candidate));

            List<TaskRun> results = service.findActiveCandidates(orgRepo);
            assertThat(results).singleElement().satisfies(run -> {
                assertThat(run.taskId()).isEqualTo(TaskId.of("TASK-LAZY-SAFE"));
                assertThat(run.steps()).isEmpty();
            });
            verifyNoInteractions(candidate.steps);
        }
    }

    @Test
    @DisplayName("Given oversized sanitized output when Panache is uninitialized - when recordStateChange runs - then preserves full summary in fallback")
    void testOversizedPayloadFallbackPreservesFullSummary() {
        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        String longOutput = "OVERFLOW_LOG_LINE_".repeat(300);
        SanitizedOutput sanitized = SanitizedOutput.of(longOutput, new SecretRedactionFilter());
        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .projectId(orgRepo)
            .taskId(TaskId.of("TASK-OVF"))
            .newStatus(TaskStatus.VERIFYING)
            .phaseName("COMPILE")
            .timestamp(Instant.now())
            .build();

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-OVF"))
                .thenReturn(null);
            TaskRun recorded = service.recordStateChange(event, sanitized);
            assertThat(recorded.steps()).singleElement().satisfies(step ->
                assertThat(step.outputSummary()).isEqualTo(longOutput)
            );
        }
    }

    @Test
    @DisplayName("Given persisted oversized and inline steps - when mapping toDomain - then batch-loads only overflow payloads without N+1")
    void testBatchLoadsOnlyOverflowPayloads() {
        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        String longOutput = "OVERFLOW_LOG_LINE_".repeat(300);
        SanitizedOutput sanitized = SanitizedOutput.of(longOutput, new SecretRedactionFilter());

        TaskRunEntity parent = new TaskRunEntity();
        parent.id = 77L;
        parent.projectId = orgRepo.idString();
        parent.taskId = "TASK-OVF";
        parent.status = TaskStatus.VERIFYING;
        parent.currentPhase = "COMPILE";
        parent.createdAt = Instant.now();
        parent.updatedAt = Instant.now();

        StepAuditEntity step = new StepAuditEntity();
        step.id = 99L;
        step.taskRun = parent;
        step.toolName = "COMPILE";
        step.setOutputSummary(new SanitizedOutput("t".repeat(TaskPersistenceService.INLINE_PAYLOAD_THRESHOLD_CHARS)));
        step.createdAt = Instant.now();

        StepAuditEntity inlineStep = new StepAuditEntity();
        inlineStep.id = 100L;
        inlineStep.taskRun = parent;
        inlineStep.toolName = "LINT";
        inlineStep.setOutputSummary(new SanitizedOutput("small ok"));
        inlineStep.createdAt = Instant.now();
        parent.steps = List.of(step, inlineStep);

        StepAuditPayloadEntity payload = new StepAuditPayloadEntity();
        payload.stepAudit = step;
        payload.setCompressedInput(SanitizedOutput.of("full-input", new SecretRedactionFilter()));
        payload.setCompressedOutput(sanitized);
        payload.createdAt = Instant.now();

        try (MockedStatic<StepAuditPayloadEntity> mockedPayload = mockStatic(StepAuditPayloadEntity.class)) {
            mockedPayload.when(() -> StepAuditPayloadEntity.findByStepAuditIds(List.of(99L)))
                .thenReturn(List.of(payload));

            TaskRun domain = service.toDomain(parent);
            assertThat(domain.steps()).hasSize(2);
            assertThat(domain.steps().getFirst().sanitizedInput()).isEqualTo("full-input");
            assertThat(domain.steps().getFirst().outputSummary()).isEqualTo(longOutput);
            assertThat(domain.steps().get(1).outputSummary()).isEqualTo("small ok");
            mockedPayload.verify(() -> StepAuditPayloadEntity.findByStepAuditIds(List.of(99L)), times(1));
        }
    }

    @Test
    @DisplayName("Given UTF-16 surrogate pair crossing inline truncation boundary - when truncating - then avoids split surrogate")
    void testTruncateCodePointSafe() {
        String withEmoji = "A".repeat(4095) + "\uD83D\uDE80" + "Z";
        String truncated = TaskPersistenceService.truncateCodePointSafe(withEmoji, 4096);
        assertThat(truncated).hasSize(4095);
        assertThat(Character.isHighSurrogate(truncated.charAt(truncated.length() - 1))).isFalse();
        assertThat(TaskPersistenceService.truncateCodePointSafe("short", 4096)).isEqualTo("short");
    }

    @Test
    @DisplayName("Given uninitialized Panache during batch payload lookup - when mapping toDomain - then degrades safely to inline summaries")
    void testBatchLoadPayloadsFallbackWithoutPanache() {
        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        TaskRunEntity parent = new TaskRunEntity();
        parent.id = 77L;
        parent.projectId = orgRepo.idString();
        parent.taskId = "TASK-OVF";
        parent.status = TaskStatus.VERIFYING;
        parent.currentPhase = "COMPILE";
        parent.createdAt = Instant.now();
        parent.updatedAt = Instant.now();

        StepAuditEntity step = new StepAuditEntity();
        step.id = 99L;
        step.taskRun = parent;
        step.toolName = "COMPILE";
        step.setOutputSummary(new SanitizedOutput("t".repeat(TaskPersistenceService.INLINE_PAYLOAD_THRESHOLD_CHARS)));
        step.createdAt = Instant.now();
        parent.steps = List.of(step);

        try (MockedStatic<StepAuditPayloadEntity> mockedPayload = mockStatic(StepAuditPayloadEntity.class)) {
            mockedPayload.when(() -> StepAuditPayloadEntity.findByStepAuditIds(List.of(99L)))
                .thenThrow(new IllegalStateException("no persistence"));
            assertThat(service.toDomain(parent).steps()).hasSize(1);
        }
    }

    @Test
    @DisplayName("Given oversized sanitized output exceeding 1 MB UTF-8 cap - when recordStateChange runs - then truncates before compression without failing")
    void testOversizedPayloadExceedingMaxBytesIsTruncated() {
        ProjectId orgRepo = ProjectId.fromCoordinate("org/repo");
        String hugeOutput = "X".repeat(PayloadCodec.DEFAULT_MAX_UNCOMPRESSED_BYTES + 128);
        SanitizedOutput sanitized = new SanitizedOutput(hugeOutput);
        TaskStateChangeEvent event = TaskStateChangeEvent.builder()
            .projectId(orgRepo)
            .taskId(TaskId.of("TASK-HUGE"))
            .newStatus(TaskStatus.VERIFYING)
            .phaseName("TEST")
            .timestamp(Instant.now())
            .build();

        try (MockedStatic<TaskRunEntity> mockedTask = mockStatic(TaskRunEntity.class)) {
            mockedTask.when(() -> TaskRunEntity.findByProjectAndTask(orgRepo.idString(), "TASK-HUGE"))
                .thenReturn(null);
            TaskRun recorded = service.recordStateChange(event, sanitized);
            assertThat(recorded.steps()).singleElement().satisfies(step ->
                assertThat(step.outputSummary()).hasSize(hugeOutput.length())
            );
        }
    }
}
