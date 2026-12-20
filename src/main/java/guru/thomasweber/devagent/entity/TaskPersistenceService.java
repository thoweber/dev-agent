package guru.thomasweber.devagent.entity;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;
import org.jspecify.annotations.Nullable;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.StepAudit;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStateChangeEvent;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.workspace.SanitizedOutput;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Encapsulated persistence adapter and mapping sink for TaskRun and StepAudit entities.
 * Strictly prevents Panache entities from leaking into external domain and workspace services.
 */
@ApplicationScoped
@RegisterForReflection
public class TaskPersistenceService {

    private static final Logger LOG = Logger.getLogger(TaskPersistenceService.class);
    static final int INLINE_PAYLOAD_THRESHOLD_CHARS = 4096;

    @Transactional
    public Optional<TaskRun> findByProjectAndTask(ProjectId projectId, TaskId taskId) {
        try {
            TaskRunEntity entity = TaskRunEntity.findByProjectAndTask(projectId.idString(), taskId.value());
            return Optional.ofNullable(entity).map(this::toDomain);
        } catch (IllegalStateException | NullPointerException _) {
            return Optional.empty();
        }
    }

    @Transactional
    public List<TaskRun> findActiveCandidates(ProjectId projectId) {
        try {
            List<TaskRunEntity> candidates = TaskRunEntity.findActiveByProject(projectId.idString());
            return candidates.stream().map(this::toDomainSummary).toList();
        } catch (IllegalStateException | NullPointerException _) {
            return List.of();
        }
    }

    @Transactional
    public long countByProject(ProjectId projectId) {
        try {
            return TaskRunEntity.count("projectId", projectId.idString());
        } catch (IllegalStateException | NullPointerException _) {
            return 0L;
        }
    }

    @Transactional
    public TaskRun recordStateChange(TaskStateChangeEvent event, SanitizedOutput sanitizedSummary) {
        String projectId = event.projectId().idString();
        String taskId = event.taskId().value();
        TaskRunEntity entity = null;
        try {
            entity = TaskRunEntity.findByProjectAndTask(projectId, taskId);
        } catch (IllegalStateException | NullPointerException e) {
            LOG.debugf(e, "Uninitialized persistence runtime fallback during recordStateChange: %s", e.getMessage());
        }
        if (isNull(entity)) {
            entity = new TaskRunEntity();
            entity.projectId = projectId;
            entity.taskId = taskId;
            entity.status = event.newStatus();
            entity.currentPhase = event.phaseName();
            entity.createdAt = event.timestamp();
            entity.updatedAt = event.timestamp();
            entity.steps = new ArrayList<>();
        } else {
            entity.status = event.newStatus();
            entity.currentPhase = event.phaseName();
            entity.updatedAt = event.timestamp();
        }

        persistEntity(entity);

        StepAuditEntity recordedStep = recordStepIfPresent(entity, event, sanitizedSummary, projectId, taskId);
        TaskRun domain = toDomain(entity);
        if (nonNull(recordedStep) && isNull(recordedStep.id) && !sanitizedSummary.isBlank()) {
            return restoreUnpersistedSummary(domain, recordedStep, sanitizedSummary.value());
        }
        return domain;
    }

    private @Nullable StepAuditEntity recordStepIfPresent(
        TaskRunEntity entity,
        TaskStateChangeEvent event,
        SanitizedOutput sanitizedSummary,
        String projectId,
        String taskId
    ) {
        if (sanitizedSummary.isBlank()) {
            return null;
        }
        StepAuditEntity step = new StepAuditEntity();
        step.taskRun = entity;
        step.toolName = event.phaseName();
        String rawSummary = sanitizedSummary.value();
        boolean overflow = rawSummary.length() > INLINE_PAYLOAD_THRESHOLD_CHARS;
        if (overflow) {
            step.setOutputSummary(new SanitizedOutput(
                truncateCodePointSafe(rawSummary, INLINE_PAYLOAD_THRESHOLD_CHARS)
            ));
        } else {
            step.setOutputSummary(sanitizedSummary);
        }
        step.exitCode = 0;
        step.durationMs = 0L;
        step.createdAt = event.timestamp();
        persistEntity(step);
        if (overflow) {
            persistOverflowPayload(step, event.timestamp(), rawSummary, projectId, taskId);
        }
        if (isNull(entity.steps)) {
            entity.steps = new ArrayList<>();
        }
        entity.steps.add(step);
        return step;
    }

    private void persistOverflowPayload(
        StepAuditEntity step,
        Instant createdAt,
        String rawSummary,
        String projectId,
        String taskId
    ) {
        String boundedSummary = PayloadCodec.truncateToUtf8Bytes(
            rawSummary, PayloadCodec.DEFAULT_MAX_UNCOMPRESSED_BYTES
        );
        if (boundedSummary.length() < rawSummary.length()) {
            LOG.warnf(
                "Truncated oversized audit payload for %s/%s from %d chars to fit %d-byte limit",
                projectId, taskId, rawSummary.length(), PayloadCodec.DEFAULT_MAX_UNCOMPRESSED_BYTES
            );
        }
        StepAuditPayloadEntity payload = new StepAuditPayloadEntity();
        payload.stepAudit = step;
        payload.setCompressedOutput(new SanitizedOutput(boundedSummary));
        payload.createdAt = createdAt;
        persistEntity(payload);
    }

    private static TaskRun restoreUnpersistedSummary(TaskRun domain, StepAuditEntity fallbackStep, String fullSummary) {
        List<StepAudit> steps = new ArrayList<>(domain.steps());
        for (int i = steps.size() - 1; i >= 0; i--) {
            StepAudit candidate = steps.get(i);
            if (candidate.id() == 0L
                && Objects.equals(candidate.toolName(), fallbackStep.toolName)
                && Objects.equals(candidate.createdAt(), fallbackStep.createdAt)) {
                steps.set(i, candidate.toBuilder().outputSummary(fullSummary).build());
                break;
            }
        }
        return domain.toBuilder().steps(List.copyOf(steps)).build();
    }

    @Transactional
    public TaskRun saveTask(TaskRun taskRun) {
        String projectId = taskRun.projectId().idString();
        String taskId = taskRun.taskId().value();
        TaskRunEntity entity = null;
        try {
            entity = TaskRunEntity.findByProjectAndTask(projectId, taskId);
        } catch (IllegalStateException | NullPointerException e) {
            LOG.debugf(e, "Uninitialized persistence runtime fallback during saveTask: %s", e.getMessage());
        }
        if (isNull(entity)) {
            entity = new TaskRunEntity();
            entity.projectId = projectId;
            entity.taskId = taskId;
            entity.createdAt = taskRun.createdAt();
        }
        entity.status = taskRun.status();
        entity.currentPhase = taskRun.currentPhase();
        entity.branchName = taskRun.branch().value();
        entity.baseCommit = taskRun.baseCommit().map(CommitSha::value).orElse("");
        entity.checkpointStash = taskRun.checkpointStash();
        entity.pid = taskRun.pid().value();
        entity.retryCount = taskRun.retryCount();
        entity.updatedAt = taskRun.updatedAt();
        entity.userStory = taskRun.userStory();
        entity.approvedPlanJson = taskRun.approvedPlanJson();
        persistEntity(entity);
        return toDomain(entity);
    }

    @Transactional
    public void deleteAll() {
        StepAuditPayloadEntity.deleteAll();
        StepAuditEntity.deleteAll();
        TaskRunEntity.deleteAll();
    }

    private void persistEntity(PanacheEntityBase entity) {
        try {
            entity.persist();
        } catch (IllegalStateException | NullPointerException e) {
            LOG.debugf(e, "Panache runtime uninitialized during persist: %s", e.getMessage());
        }
    }

    public TaskRun toDomain(TaskRunEntity entity) {
        List<StepAudit> stepAudits = new ArrayList<>();
        if (nonNull(entity.steps)) {
            Map<Long, StepAuditPayloadEntity> payloadsByStepId = batchLoadPayloads(entity.steps);
            for (StepAuditEntity stepEntity : entity.steps) {
                stepAudits.add(toStepAudit(stepEntity, payloadsByStepId));
            }
        }
        return toDomain(entity, stepAudits);
    }

    private static StepAudit toStepAudit(
        StepAuditEntity stepEntity,
        Map<Long, StepAuditPayloadEntity> payloadsByStepId
    ) {
        String sanitizedInput = Objects.requireNonNullElse(stepEntity.sanitizedInput, "");
        String outputSummary = Objects.requireNonNullElse(stepEntity.outputSummary, "");
        StepAuditPayloadEntity payload = nonNull(stepEntity.id) ? payloadsByStepId.get(stepEntity.id) : null;
        if (nonNull(payload)) {
            String expandedIn = payload.decompressInput();
            if (!expandedIn.isEmpty()) {
                sanitizedInput = expandedIn;
            }
            String expandedOut = payload.decompressOutput();
            if (!expandedOut.isEmpty()) {
                outputSummary = expandedOut;
            }
        }
        return StepAudit.builder()
            .id(Objects.requireNonNullElse(stepEntity.id, 0L))
            .toolName(Objects.requireNonNullElse(stepEntity.toolName, ""))
            .sanitizedInput(sanitizedInput)
            .outputSummary(outputSummary)
            .durationMs(stepEntity.durationMs)
            .exitCode(stepEntity.exitCode)
            .createdAt(Objects.requireNonNullElse(stepEntity.createdAt, Instant.EPOCH))
            .build();
    }

    private Map<Long, StepAuditPayloadEntity> batchLoadPayloads(List<StepAuditEntity> steps) {
        List<Long> candidateIds = new ArrayList<>();
        for (StepAuditEntity step : steps) {
            if (isNull(step.id)) {
                continue;
            }
            int inLen = Objects.requireNonNullElse(step.sanitizedInput, "").length();
            int outLen = Objects.requireNonNullElse(step.outputSummary, "").length();
            if (inLen >= INLINE_PAYLOAD_THRESHOLD_CHARS - 1 || outLen >= INLINE_PAYLOAD_THRESHOLD_CHARS - 1) {
                candidateIds.add(step.id);
            }
        }
        if (candidateIds.isEmpty()) {
            return Map.of();
        }
        try {
            List<StepAuditPayloadEntity> payloads = StepAuditPayloadEntity.findByStepAuditIds(candidateIds);
            Map<Long, StepAuditPayloadEntity> map = HashMap.newHashMap(payloads.size());
            for (StepAuditPayloadEntity payload : payloads) {
                if (nonNull(payload.stepAudit) && nonNull(payload.stepAudit.id)) {
                    map.put(payload.stepAudit.id, payload);
                }
            }
            return map;
        } catch (IllegalStateException | NullPointerException _) {
            return Map.of();
        }
    }

    static String truncateCodePointSafe(String value, int maxChars) {
        if (value.length() <= maxChars) {
            return value;
        }
        int end = maxChars;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    private TaskRun toDomainSummary(TaskRunEntity entity) {
        return toDomain(entity, List.of());
    }

    private TaskRun toDomain(TaskRunEntity entity, List<StepAudit> stepAudits) {
        TaskId taskId = TaskId.of(Objects.requireNonNullElse(entity.taskId, ""));
        String rawBranch = Objects.requireNonNullElse(entity.branchName, "");
        BranchName branch;
        if (rawBranch.isBlank()) {
            branch = BranchName.forTask(taskId);
        } else {
            branch = BranchName.of(rawBranch);
        }
        String rawBaseCommit = Objects.requireNonNullElse(entity.baseCommit, "");
        CommitSha baseCommit = null;
        if (!rawBaseCommit.isBlank()) {
            baseCommit = CommitSha.of(rawBaseCommit);
        }
        return TaskRun.builder()
            .id(Objects.requireNonNullElse(entity.id, 0L))
            .projectId(ProjectId.parseOrFromCoordinate(Objects.requireNonNullElse(entity.projectId, "")))
            .taskId(taskId)
            .status(Objects.requireNonNullElse(entity.status, TaskStatus.PLANNING))
            .currentPhase(Objects.requireNonNullElse(entity.currentPhase, ""))
            .branch(branch)
            .baseCommit(baseCommit)
            .checkpointStash(Objects.requireNonNullElse(entity.checkpointStash, ""))
            .pid(Pid.of(Objects.requireNonNullElse(entity.pid, 0L)))
            .retryCount(entity.retryCount)
            .createdAt(Objects.requireNonNullElse(entity.createdAt, Instant.EPOCH))
            .updatedAt(Objects.requireNonNullElse(entity.updatedAt, Instant.EPOCH))
            .userStory(Objects.requireNonNullElse(entity.userStory, ""))
            .approvedPlanJson(Objects.requireNonNullElse(entity.approvedPlanJson, ""))
            .steps(stepAudits)
            .build();
    }
}
