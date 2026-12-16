package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.workspace.MarkdownParserService.ParsedMarkdown;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.StepAudit;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.ChatMessage;
import guru.thomasweber.devagent.model.ModelCost;
import guru.thomasweber.devagent.model.Pid;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskRun;
import guru.thomasweber.devagent.model.TaskStateChangeEvent;
import guru.thomasweber.devagent.model.WorktreeState;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.TransactionSynchronizationRegistry;
import jakarta.transaction.Transactional;
import org.jboss.logging.Logger;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import static java.util.Objects.nonNull;

/**
 * Service that synchronizes database transitions to human-readable Markdown run journals.
 * Consumes decoupled domain models and delegates entity operations to TaskPersistenceService.
 */
@ApplicationScoped
public class StateSyncService {

    private static final Logger LOG = Logger.getLogger(StateSyncService.class);

    private final WorkspaceContextResolver workspaceResolver;
    private final SecretRedactionFilter secretFilter;
    private final TaskPersistenceService persistenceService;
    private final MarkdownParserService markdownParserService;
    private final @Nullable Instance<TransactionSynchronizationRegistry> registryInstance;
    private final StateSocketService stateSocketService;

    @Inject
    public StateSyncService(
        WorkspaceContextResolver workspaceResolver,
        SecretRedactionFilter secretFilter,
        TaskPersistenceService persistenceService,
        MarkdownParserService markdownParserService,
        Instance<TransactionSynchronizationRegistry> registryInstance,
        StateSocketService stateSocketService
    ) {
        this.workspaceResolver = workspaceResolver;
        this.secretFilter = secretFilter;
        this.persistenceService = persistenceService;
        this.markdownParserService = markdownParserService;
        this.registryInstance = registryInstance;
        this.stateSocketService = stateSocketService;
    }

    public StateSyncService(
        WorkspaceContextResolver workspaceResolver,
        SecretRedactionFilter secretFilter,
        TaskPersistenceService persistenceService,
        MarkdownParserService markdownParserService,
        StateSocketService stateSocketService
    ) {
        this.workspaceResolver = workspaceResolver;
        this.secretFilter = secretFilter;
        this.persistenceService = persistenceService;
        this.markdownParserService = markdownParserService;
        this.registryInstance = null;
        this.stateSocketService = stateSocketService;
    }

    @Transactional
    public void onStateTransition(@Observes TaskStateChangeEvent event) {
        SanitizedOutput sanitizedSummary = SanitizedOutput.empty();
        if (!event.stepSummary().isBlank()) {
            sanitizedSummary = secretFilter.sanitize(event.stepSummary());
        }

        TaskRun persisted = persistenceService.recordStateChange(event, sanitizedSummary);
        scheduleMarkdownProjection(persisted);
    }

    private void scheduleMarkdownProjection(TaskRun taskRun) {
        if (nonNull(registryInstance) && registryInstance.isResolvable()) {
            try {
                TransactionSynchronizationRegistry registry = registryInstance.get();
                if (registry.getTransactionStatus() == Status.STATUS_ACTIVE) {
                    registerPostCommitProjection(registry, taskRun);
                    return;
                }
            } catch (Exception e) {
                LOG.warnf(e, "Failed to register transaction synchronization: %s", e.getMessage());
            }
        }
        projectToMarkdown(taskRun);
    }

    private void registerPostCommitProjection(TransactionSynchronizationRegistry registry, TaskRun taskRun) {
        registry.registerInterposedSynchronization(new Synchronization() {
            @Override
            public void beforeCompletion() {
                // No-op
            }

            @Override
            public void afterCompletion(int status) {
                if (status == Status.STATUS_COMMITTED) {
                    projectToMarkdown(taskRun);
                }
            }
        });
    }

    public void projectToMarkdown(TaskRun taskRun) {
        projectToMarkdown(workspaceResolver.resolveRepoRoot(), taskRun);
    }

    public void projectToMarkdown(Path targetRepoRoot, TaskRun taskRun) {
        TaskId safeTaskId = TaskId.of(taskRun.taskId());

        String formattedUpdatedAt = Instant.EPOCH.equals(taskRun.updatedAt())
            ? "unknown"
            : DateTimeFormatter.ISO_INSTANT.format(taskRun.updatedAt());
        String markdown = String.format("""
            ---
            task_id: "%s"
            project_id: "%s"
            status: "%s"
            current_phase: "%s"
            branch: "%s"
            base_commit: "%s"
            checkpoint_stash: "%s"
            pid: %d
            retry_count: %d
            updated_at: "%s"
            ---

            # Task Execution Journal: %s

            ## User Story
            %s

            ## Approved Implementation Plan
            ```json
            %s
            ```

            ## Step Execution History
            %s
            """,
            taskRun.taskId(),
            escapeYamlQuoted(taskRun.projectId()),
            taskRun.status(),
            escapeYamlQuoted(String.valueOf(taskRun.currentPhase())),
            escapeYamlQuoted(taskRun.branch().isBlank() ? "unassigned" : taskRun.branch()),
            escapeYamlQuoted(taskRun.baseCommit().isBlank() ? "HEAD" : taskRun.baseCommit()),
            escapeYamlQuoted(taskRun.checkpointStash().isBlank() ? "none" : taskRun.checkpointStash()),
            taskRun.pid(),
            taskRun.retryCount(),
            formattedUpdatedAt,
            taskRun.taskId(),
            taskRun.userStory().isBlank() ? "None specified" : taskRun.userStory(),
            taskRun.approvedPlanJson().isBlank() ? "{}" : taskRun.approvedPlanJson(),
            renderStepsHistory(taskRun)
        );

        try {
            Path repoRoot = targetRepoRoot.toRealPath();
            Path targetRunsDir = repoRoot.resolve(".agents/runs");
            RepoPath runsDir = RepoPath.of(targetRunsDir, repoRoot);
            Files.createDirectories(runsDir.toPath());
            RepoPath journalFile = runsDir.resolve(safeTaskId.value() + ".md");

            PathGuard.writeOwnerOnlyAtomically(journalFile.toPath(), secretFilter.sanitize(markdown).value());
            mirrorStateSocketIfWorktreeExists(repoRoot, taskRun);
        } catch (IOException e) {
            LOG.warnf(e, "Failed to project Markdown state journal: %s", e.getMessage());
        }
    }

    private void mirrorStateSocketIfWorktreeExists(Path repoRoot, TaskRun taskRun) {
        TaskId taskId = TaskId.of(taskRun.taskId());
        Path worktreeDir = WorktreeLayout.forRoot(repoRoot).worktreeDir(taskId);
        if (!Files.isDirectory(worktreeDir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Optional<WorktreeState> existing = stateSocketService.readState(repoRoot, taskId);
        Pid pid = existing.map(WorktreeState::pid).orElse(Pid.NONE);
        if (taskRun.pid() > 0L) {
            pid = Pid.of(taskRun.pid());
        }
        BranchName branch = existing.map(WorktreeState::branch)
            .orElseGet(() -> BranchName.forTask(taskId));
        if (!taskRun.branch().isBlank()) {
            branch = BranchName.of(taskRun.branch());
        }
        WorktreeState updated = WorktreeState.builder()
            .taskId(taskId)
            .projectId(parseProjectId(taskRun.projectId()))
            .status(taskRun.status())
            .modelCost(existing.map(WorktreeState::modelCost).orElse(ModelCost.ZERO))
            .pid(pid)
            .branch(branch)
            .worktreePath(worktreeDir)
            .startedAt(existing.map(WorktreeState::startedAt).orElse(taskRun.createdAt()))
            .updatedAt(taskRun.updatedAt())
            .lastMessage(existing.map(WorktreeState::lastMessage).orElseGet(() -> ChatMessage.of(taskRun.currentPhase())))
            .build();
        stateSocketService.writeHeartbeat(repoRoot, updated);
    }

    private static ProjectId parseProjectId(String raw) {
        if (raw.isBlank()) {
            return ProjectId.fromCoordinate("unknown");
        }
        try {
            return ProjectId.fromString(raw);
        } catch (IllegalArgumentException _) {
            return ProjectId.fromCoordinate(raw);
        }
    }

    /**
     * Reads and parses a persisted task execution journal using MarkdownParserService.
     *
     * @param taskId the task ID to read
     * @return parsed markdown containing YAML frontmatter and structural sections, or empty if not found
     */
    public Optional<ParsedMarkdown> readTaskJournal(String taskId) {
        TaskId safeTaskId = TaskId.of(taskId);
        try {
            Path repoRoot = workspaceResolver.resolveRepoRoot().toRealPath();
            Path targetRunsDir = repoRoot.resolve(".agents/runs");
            RepoPath runsDir = RepoPath.of(targetRunsDir, repoRoot);
            RepoPath journalFile = runsDir.resolve(safeTaskId.value() + ".md");
            if (!Files.isRegularFile(journalFile.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            String content = PathGuard.readRegularFileBounded(journalFile.toPath(), PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
            return Optional.of(markdownParserService.parse(content));
        } catch (IOException e) {
            LOG.warnf(e, "Failed to read Markdown state journal for taskId=%s: %s", taskId, e.getMessage());
            return Optional.empty();
        }
    }

    private static String escapeYamlQuoted(String value) {
        return value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", " ")
            .replace("\n", " ");
    }

    private String renderStepsHistory(TaskRun taskRun) {
        if (taskRun.steps().isEmpty()) {
            return "- No steps executed yet.";
        }
        StringBuilder sb = new StringBuilder();
        for (StepAudit step : taskRun.steps()) {
            String marker = " ";
            if (step.exitCode() == 0) {
                marker = "x";
            }
            sb.append(String.format("- [%s] **%s** (%dms): %s%n",
                marker,
                step.toolName(),
                step.durationMs(),
                step.outputSummary()
            ));
        }
        return sb.toString();
    }
}
