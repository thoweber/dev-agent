package guru.thomasweber.devagent.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import guru.thomasweber.devagent.workspace.MarkdownParserService;
import guru.thomasweber.devagent.workspace.MarkdownParserService.ParsedMarkdown;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.ModelCost;
import guru.thomasweber.devagent.model.ProjectId;
import guru.thomasweber.devagent.model.StatusPayload;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.StateSocketService;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import guru.thomasweber.devagent.workspace.WorktreeLayout;
import io.quarkus.arc.Unremovable;
import jakarta.enterprise.context.Dependent;
import jakarta.inject.Inject;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import static java.util.Objects.nonNull;

@Dependent
@Unremovable
@Command(
    name = "status",
    description = "Displays non-locking telemetry and active task progress from state.json sockets",
    mixinStandardHelpOptions = true
)
public class StatusCommand extends BaseAgentCommand {

    private static final String EMPTY_MESSAGE = "No active background tasks detected.";

    @Option(names = {"--all"}, description = "Show all historical and active task statuses")
    private boolean all;

    @Option(names = {"--json"}, description = "Output status formatted as JSON")
    private boolean json;

    private final StateSocketService socketService;
    private final MarkdownParserService markdownParserService;
    private final ObjectMapper objectMapper;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public StatusCommand(
        StateSocketService socketService,
        MarkdownParserService markdownParserService,
        ObjectMapper objectMapper,
        SecretRedactionFilter secretFilter
    ) {
        this.socketService = socketService;
        this.markdownParserService = markdownParserService;
        this.objectMapper = objectMapper;
        this.secretFilter = secretFilter;
    }

    public StatusCommand(
        StateSocketService socketService,
        MarkdownParserService markdownParserService,
        ObjectMapper objectMapper
    ) {
        this(socketService, markdownParserService, objectMapper, new SecretRedactionFilter());
    }

    @Override
    public void run() {
        PrintWriter out = getOut();
        WorkspaceContextResolver resolver = getWorkspaceContextResolver();
        Path repoRoot = resolver.resolveRepoRoot();

        List<WorktreeState> tasks = collectTasks(repoRoot);
        if (json) {
            printJson(out, tasks);
            return;
        }

        out.println("[dev-agent] Checking active task sockets...");
        if (tasks.isEmpty()) {
            out.println("[dev-agent] " + EMPTY_MESSAGE);
            return;
        }

        for (WorktreeState state : tasks) {
            String liveness = resolveLivenessLabel(state);
            String stage = state.lastMessage().isBlank() ? state.status().name() : state.lastMessage().value();
            String formattedCost = state.modelCost().usd().toPlainString();
            out.printf(
                "[dev-agent] %s | %s (%s) | phase=%s | tokens=%d | cost=$%s | branch=%s%n",
                state.taskId(),
                state.status(),
                liveness,
                stage,
                state.modelCost().tokens(),
                formattedCost,
                state.branch()
            );
        }
    }

    private List<WorktreeState> collectTasks(Path repoRoot) {
        Map<String, WorktreeState> byId = new LinkedHashMap<>();
        for (WorktreeState socketState : socketService.readAllStates(repoRoot)) {
            byId.put(socketState.taskId().value(), socketState);
        }
        if (all) {
            readHistoricalMarkdownStates(repoRoot).forEach(hist -> byId.putIfAbsent(hist.taskId().value(), hist));
        }
        return new ArrayList<>(byId.values());
    }

    private List<WorktreeState> readHistoricalMarkdownStates(Path repoRoot) {
        Path runsDir = repoRoot.resolve(".agents").resolve("runs");
        if (Files.isSymbolicLink(repoRoot.resolve(".agents")) || !Files.isDirectory(runsDir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<WorktreeState> historical = new ArrayList<>();
        try (Stream<Path> files = Files.list(runsDir)) {
            for (Path file : files
                .filter(p -> p.getFileName().toString().endsWith(".md"))
                .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                .sorted()
                .toList()) {
                parseJournalToState(repoRoot, file).ifPresent(historical::add);
            }
        } catch (IOException _) {
            return List.of();
        }
        return historical;
    }

    private Optional<WorktreeState> parseJournalToState(Path repoRoot, Path journalFile) {
        try {
            WorktreeLayout.validateNoSymlinks(repoRoot, journalFile);
            String content = PathGuard.readRegularFileBounded(journalFile, PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
            ParsedMarkdown parsed = markdownParserService.parse(content);
            Map<String, List<String>> meta = parsed.metadata();
            Optional<String> taskIdOpt = firstMeta(meta, "task_id");
            if (taskIdOpt.isEmpty() || taskIdOpt.get().isBlank()) {
                return Optional.empty();
            }
            TaskStatus status = parseStatus(firstMeta(meta, "status").orElse(""));
            TaskId safeTaskId = TaskId.of(taskIdOpt.get());
            String rawBranch = sanitizeMeta(firstMeta(meta, "branch").orElse("")).replace("***", "");
            BranchName branch = parseBranchName(rawBranch, safeTaskId);
            String rawProjectId = firstMeta(meta, "project_id").orElse("");
            ProjectId projectId = parseProjectId(rawProjectId);
            Instant updatedAt = parseInstant(firstMeta(meta, "updated_at").orElse("")).orElse(Instant.EPOCH);
            return Optional.of(WorktreeState.builder()
                .taskId(safeTaskId)
                .projectId(projectId)
                .status(status)
                .modelCost(ModelCost.ZERO)
                .branch(branch)
                .updatedAt(updatedAt)
                .build());
        } catch (IOException _) {
            return Optional.empty();
        }
    }

    private String sanitizeMeta(String raw) {
        if (raw.isBlank()) {
            return "";
        }
        return secretFilter.sanitize(raw).value();
    }

    private Optional<String> firstMeta(Map<String, List<String>> meta, String key) {
        List<String> values = meta.get(key);
        if (nonNull(values) && !values.isEmpty()) {
            return Optional.of(values.getFirst());
        }
        return Optional.empty();
    }

    private TaskStatus parseStatus(String raw) {
        if (raw.isBlank()) {
            return TaskStatus.COMPLETED;
        }
        try {
            return TaskStatus.valueOf(raw.trim());
        } catch (IllegalArgumentException _) {
            return TaskStatus.COMPLETED;
        }
    }

    private BranchName parseBranchName(String raw, TaskId taskId) {
        if (raw.isBlank()) {
            return BranchName.forTask(taskId);
        }
        try {
            return BranchName.of(raw);
        } catch (SecurityException _) {
            return BranchName.forTask(taskId);
        }
    }

    private ProjectId parseProjectId(String raw) {
        if (raw.isBlank()) {
            return ProjectId.fromCoordinate("unknown");
        }
        try {
            return ProjectId.fromString(raw);
        } catch (IllegalArgumentException _) {
            return ProjectId.fromCoordinate(raw);
        }
    }

    private Optional<Instant> parseInstant(String raw) {
        if (raw.isBlank() || "unknown".equals(raw)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(raw.trim()));
        } catch (DateTimeParseException _) {
            return Optional.empty();
        }
    }

    private String resolveLivenessLabel(WorktreeState state) {
        if (state.status() == TaskStatus.QUEUED) {
            return "QUEUED";
        }
        if (state.status().isTerminal()) {
            return state.status().name();
        }
        if (socketService.isProcessAlive(state)) {
            return "RUNNING pid=" + state.pid();
        }
        return "STALE";
    }

    private void printJson(PrintWriter out, List<WorktreeState> tasks) {
        if (tasks.isEmpty()) {
            out.println("{\"activeTasks\":[],\"message\":\"" + EMPTY_MESSAGE + "\"}");
            return;
        }
        StatusPayload payload = new StatusPayload(tasks, "Found " + tasks.size() + " task(s).");
        try {
            out.println(objectMapper.writeValueAsString(payload));
        } catch (JsonProcessingException e) {
            String message = ("Serialization error: " + Objects.toString(e.getMessage(), "Unknown error"))
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
            out.println("{\"activeTasks\":[],\"message\":\"" + message + "\"}");
        }
    }

    public boolean isAll() {
        return all;
    }

    public boolean isJson() {
        return json;
    }
}
