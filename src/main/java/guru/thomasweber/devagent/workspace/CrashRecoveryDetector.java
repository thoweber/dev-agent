package guru.thomasweber.devagent.workspace;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Detects orphaned or interrupted background tasks whose OS processes terminated unexpectedly.
 */
@ApplicationScoped
public class CrashRecoveryDetector {

    private final ProjectIdResolver projectResolver;
    private final TaskPersistenceService persistenceService;
    private final WorkspaceContextResolver workspaceResolver;

    @Inject
    public CrashRecoveryDetector(
        ProjectIdResolver projectResolver,
        TaskPersistenceService persistenceService,
        WorkspaceContextResolver workspaceResolver
    ) {
        this.projectResolver = projectResolver;
        this.persistenceService = persistenceService;
        this.workspaceResolver = workspaceResolver;
    }

    public CrashRecoveryDetector() {
        this(new ProjectIdResolver(), new TaskPersistenceService(), new WorkspaceContextResolver());
    }

    public Path resolveWorktreeDir(String taskId) {
        return workspaceResolver.resolveWorktreeDir(taskId);
    }

    public boolean isTaskResumable(TaskRun task) {
        if (task.status().isTerminal()) {
            return false;
        }
        if (task.pid().isPresent() && ProcessHandle.of(task.pid().value()).filter(ProcessHandle::isAlive).isPresent()) {
            return false;
        }
        Path worktreeDir = resolveWorktreeDir(task.taskId().value());
        return Files.isDirectory(worktreeDir);
    }

    public List<TaskRun> findAllResumableTasks() {
        return findAllResumableTasks(projectResolver.resolveProjectId());
    }

    public List<TaskRun> findAllResumableTasks(ProjectId projectId) {
        List<TaskRun> candidates = persistenceService.findActiveCandidates(projectId);
        return candidates.stream().filter(this::isTaskResumable).toList();
    }

    public Optional<TaskRun> findResumableTaskById(ProjectId projectId, TaskId taskId) {
        Optional<TaskRun> candidate = persistenceService.findByProjectAndTask(projectId, taskId);
        return candidate.filter(this::isTaskResumable);
    }

    public Optional<TaskRun> findResumableTaskById(ProjectId projectId, String taskId) {
        return findResumableTaskById(projectId, TaskId.of(taskId));
    }

    public Optional<TaskRun> findResumableTask() {
        return findAllResumableTasks().stream().findFirst();
    }

    public Optional<TaskRun> findResumableTask(ProjectId projectId) {
        return findAllResumableTasks(projectId).stream().findFirst();
    }
}
