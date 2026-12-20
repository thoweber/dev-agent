package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.AdrContextRetriever;
import guru.thomasweber.devagent.cognitive.LlmTelemetryRecorder;
import guru.thomasweber.devagent.cognitive.LoopCircuitBreaker;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CommitMessage;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.model.CiCheckRun;
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.DeliveryDuration;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.tool.CodeWorkspaceTools;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;


/**
 * Polls GitHub Actions check-runs via {@link GitHubCiGateway} and runs bounded autonomous CI
 * remediation loops using sanitized logs, {@link LoopCircuitBreaker}, {@link AdrContextRetriever},
 * {@link VerifiedBranchPublisher}, and rollback protection (ADR-009, ADR-014, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class RemoteCiHealingService {

    private static final Set<String> FAILING_CONCLUSIONS = Set.of(
        "failure",
        "timed_out",
        "action_required",
        "cancelled",
        "startup_failure"
    );
    private static final Set<String> PASSING_CONCLUSIONS = Set.of(
        "success",
        "neutral",
        "skipped"
    );

    private final GitHubCiGateway ciGateway;
    private final RemoteRemediationAiService remediationAiService;
    private final AdrContextRetriever adrRetriever;
    private final VerifiedBranchPublisher branchPublisher;
    private final LoopCircuitBreaker circuitBreaker;
    private final Clock clock;
    private final Consumer<Duration> sleeper;
    private final @Nullable Event<UiEvent> uiEvents;

    @Inject
    public RemoteCiHealingService(
        GitHubCiGateway ciGateway,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        LoopCircuitBreaker circuitBreaker,
        Event<UiEvent> uiEvents
    ) {
        this.ciGateway = ciGateway;
        this.remediationAiService = remediationAiService;
        this.adrRetriever = adrRetriever;
        this.branchPublisher = branchPublisher;
        this.circuitBreaker = circuitBreaker;
        this.clock = Clock.systemUTC();
        this.sleeper = PollingBackoff::sleepSafely;
        this.uiEvents = uiEvents;
    }

    public RemoteCiHealingService(
        GitHubCiGateway ciGateway,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        LoopCircuitBreaker circuitBreaker
    ) {
        this(
            ciGateway,
            remediationAiService,
            adrRetriever,
            branchPublisher,
            circuitBreaker,
            Clock.systemUTC(),
            PollingBackoff::sleepSafely
        );
    }

    public RemoteCiHealingService(
        GitHubCiGateway ciGateway,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        LoopCircuitBreaker circuitBreaker,
        Clock clock,
        Consumer<Duration> sleeper
    ) {
        this.ciGateway = ciGateway;
        this.remediationAiService = remediationAiService;
        this.adrRetriever = adrRetriever;
        this.branchPublisher = branchPublisher;
        this.circuitBreaker = circuitBreaker;
        this.clock = clock;
        this.sleeper = sleeper;
        this.uiEvents = null;
    }

    @RegisterForReflection
    @Getter
    @Accessors(fluent = true)
    @EqualsAndHashCode
    @ToString
    @Builder(toBuilder = true)
    public static final class CiHealingRequest {

        private final Path repoRoot;
        private final Path worktreePath;
        private final GitHubCoordinate coordinate;
        private final String token;
        private final TaskId taskId;
        private final BranchName branch;
        private final CommitSha headSha;
        private final @Nullable CommitSha baseCommit;
        private final String rulesContext;
        private final TargetDir targetDir;
        private final DevAgentConfig.DeliveryConfig deliveryConfig;
        private final DevAgentConfig.BudgetConfig budgetConfig;

        @SuppressWarnings({"java:S107", "java:S1144"})
        private CiHealingRequest(
            Path repoRoot,
            Path worktreePath,
            GitHubCoordinate coordinate,
            String token,
            TaskId taskId,
            BranchName branch,
            CommitSha headSha,
            @Nullable CommitSha baseCommit,
            String rulesContext,
            TargetDir targetDir,
            DevAgentConfig.DeliveryConfig deliveryConfig,
            DevAgentConfig.BudgetConfig budgetConfig
        ) {
            this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot must not be null");
            this.worktreePath = Objects.requireNonNull(worktreePath, "worktreePath must not be null");
            this.coordinate = Objects.requireNonNull(coordinate, "coordinate must not be null");
            this.token = token;
            this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
            this.branch = Objects.requireNonNull(branch, "branch must not be null");
            this.headSha = Objects.requireNonNull(headSha, "headSha must not be null");
            this.baseCommit = baseCommit;
            this.rulesContext = rulesContext;
            this.targetDir = Objects.requireNonNull(targetDir, "targetDir must not be null");
            this.deliveryConfig = Objects.requireNonNull(deliveryConfig, "deliveryConfig must not be null");
            this.budgetConfig = Objects.requireNonNull(budgetConfig, "budgetConfig must not be null");
        }

        public static CiHealingRequestBuilder builder() {
            return new CiHealingRequestBuilder().targetDir(TargetDir.DEFAULT);
        }

        public Optional<CommitSha> baseCommit() {
            return Optional.ofNullable(baseCommit);
        }
    }

    @RegisterForReflection
    @Getter
    @Accessors(fluent = true)
    @EqualsAndHashCode
    @ToString
    @Builder(toBuilder = true)
    public static final class CiHealingResult {

        private final CiCheckStatus status;
        private final @Nullable CommitSha headSha;
        private final int turnsUsed;
        private final String summary;

        @SuppressWarnings("java:S1144")
        private CiHealingResult(
            CiCheckStatus status,
            @Nullable CommitSha headSha,
            int turnsUsed,
            String summary
        ) {
            this.status = status;
            this.headSha = headSha;
            this.turnsUsed = turnsUsed;
            this.summary = summary;
        }

        public Optional<CommitSha> headSha() {
            return Optional.ofNullable(headSha);
        }

        public static CiHealingResultBuilder builder() {
            return new CiHealingResultBuilder()
                .status(CiCheckStatus.PASSED)
                .summary("");
        }
    }

    public CiHealingResult pollAndHeal(CiHealingRequest request) {
        DevAgentConfig.DeliveryConfig.CiConfig ciConfig = request.deliveryConfig().ci();
        if (!ciConfig.enabled()) {
            return CiHealingResult.builder()
                .status(CiCheckStatus.PASSED)
                .headSha(request.headSha())
                .turnsUsed(0)
                .summary("Remote CI polling disabled by configuration.")
                .build();
        }

        Duration timeout = DeliveryDuration.parse(ciConfig.timeout(), Duration.ofMinutes(20));
        Duration pollInterval = DeliveryDuration.parse(ciConfig.pollInterval(), Duration.ofSeconds(20));
        Optional<Pattern> filterPattern = ciConfig.jobFilterRegex()
            .filter(regex -> !regex.isBlank())
            .map(RemoteCiHealingService::compileFilterPattern);
        Predicate<String> jobNameFilter = filterPattern
            .<Predicate<String>>map(pattern -> name -> pattern.matcher(name).matches())
            .orElse(_ -> true);
        int maxTurns = Math.max(0, request.budgetConfig().maxSelfHealingRetries());

        CommitSha currentSha = request.headSha();
        int turnsUsed = 0;

        while (true) {
            PollOutcome poll = pollCheckRunsUntilDone(
                request.coordinate(), request.token(), currentSha, jobNameFilter, timeout, pollInterval
            );
            if (poll.status() == CiCheckStatus.PASSED) {
                return buildResult(CiCheckStatus.PASSED, currentSha, turnsUsed, "All remote CI checks passed.");
            }
            if (poll.status() == CiCheckStatus.TIMED_OUT) {
                return buildResult(CiCheckStatus.TIMED_OUT, currentSha, turnsUsed, "Timed out waiting for remote CI checks on " + currentSha.value());
            }
            if (turnsUsed >= maxTurns) {
                return buildResult(CiCheckStatus.FAILED, currentSha, turnsUsed, "Remote CI failed and self-healing retries (" + maxTurns + ") exhausted.");
            }

            switch (executeHealingTurn(request, poll.failingRuns(), currentSha, turnsUsed + 1)) {
                case TerminalHealing(var result) -> {
                    return result;
                }
                case ContinueHealing(var updatedTurns, var nextSha) -> {
                    turnsUsed = updatedTurns;
                    currentSha = nextSha;
                }
            }
        }
    }

    private sealed interface TurnOutcome permits ContinueHealing, TerminalHealing {}

    private record ContinueHealing(int turnsUsed, CommitSha nextSha) implements TurnOutcome {}

    private record TerminalHealing(CiHealingResult result) implements TurnOutcome {}

    private TurnOutcome executeHealingTurn(
        CiHealingRequest request,
        List<CiCheckRun> failingRuns,
        CommitSha currentSha,
        int attemptNumber
    ) {
        String failureContext = collectFailureLogs(request.coordinate(), request.token(), failingRuns, request.worktreePath());
        LoopAction breakerAction = circuitBreaker.recordFailure(request.taskId(), failureContext, request.worktreePath());
        if (breakerAction == LoopAction.TRIP_AND_HALT) {
            return new TerminalHealing(
                buildResult(CiCheckStatus.FAILED, currentSha, attemptNumber - 1, "LoopCircuitBreaker tripped during CI self-healing.")
            );
        }
        String enrichedFailure = applyCircuitBreakerWarning(breakerAction, failureContext);
        List<ArchitecturalRecord> adrs = adrRetriever.retrieveTopAdrs(request.repoRoot(), enrichedFailure, 4);
        String formattedAdrs = adrRetriever.formatAdrs(adrs);
        LlmTelemetryRecorder.runWithCostTelemetry(
            request.taskId(),
            CognitivePhase.REMEDIATION,
            "remediation",
            uiEventSink(),
            () -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
                remediationAiService.remediateCiFailure(enrichedFailure, request.rulesContext(), formattedAdrs)
            )
        );

        int maxTurns = Math.max(0, request.budgetConfig().maxSelfHealingRetries());
        VerifiedBranchPublisher.VerificationOutcome commitOutcome = branchPublisher.verifyCommitAndPush(
            VerifiedBranchPublisher.PublishRequest.builder()
                .worktreePath(request.worktreePath())
                .targetDir(request.targetDir())
                .currentSha(currentSha)
                .formattedAdrs(formattedAdrs)
                .commitMessage(CommitMessage.of("fix(ci): resolve remote build failure (attempt " + attemptNumber + ")"))
                .branch(request.branch())
                .taskId(request.taskId())
                .build()
        );
        if (commitOutcome == VerifiedBranchPublisher.VerificationOutcome.REJECTED_ROLLED_BACK) {
            if (attemptNumber >= maxTurns) {
                return new TerminalHealing(
                    buildResult(CiCheckStatus.FAILED, currentSha, attemptNumber, "Local verification or ArchitectGatekeeper rejected CI fix.")
                );
            }
            return new ContinueHealing(attemptNumber, currentSha);
        }
        if (commitOutcome == VerifiedBranchPublisher.VerificationOutcome.NO_CHANGES) {
            return new TerminalHealing(
                buildResult(CiCheckStatus.FAILED, currentSha, attemptNumber, "AI remediation produced no workspace changes for failing CI.")
            );
        }
        CommitSha updatedSha = branchPublisher.resolveCurrentCommit(request.worktreePath());
        circuitBreaker.recordSuccess(request.taskId());
        return new ContinueHealing(attemptNumber, updatedSha);
    }

    private static String applyCircuitBreakerWarning(LoopAction breakerAction, String failureContext) {
        if (breakerAction == LoopAction.INJECT_WARNING) {
            return "REPEATED FAILURE WARNING: The previous remediation hit the same error signature. Address the root cause.\n"
                + failureContext;
        }
        if (breakerAction == LoopAction.ROLLBACK_AND_PIVOT) {
            return "CIRCUIT BREAKER PIVOT WARNING: Previous remediation oscillated. Try a fundamentally different fix.\n"
                + failureContext;
        }
        return failureContext;
    }

    private static CiHealingResult buildResult(CiCheckStatus status, CommitSha headSha, int turnsUsed, String summary) {
        return CiHealingResult.builder()
            .status(status)
            .headSha(headSha)
            .turnsUsed(turnsUsed)
            .summary(summary)
            .build();
    }

    private record PollOutcome(CiCheckStatus status, List<CiCheckRun> failingRuns) {}

    private PollOutcome pollCheckRunsUntilDone(
        GitHubCoordinate coord,
        String token,
        CommitSha headSha,
        Predicate<String> jobNameFilter,
        Duration timeout,
        Duration pollInterval
    ) {
        Instant deadline = clock.instant().plus(timeout);
        while (true) {
            List<CiCheckRun> checkRuns = ciGateway.fetchCheckRuns(coord, token, headSha);
            List<CiCheckRun> matching = filterCheckRuns(checkRuns, jobNameFilter);
            boolean allCompleted = !matching.isEmpty() && matching.stream()
                .allMatch(item -> "completed".equalsIgnoreCase(item.status()));
            if (allCompleted) {
                List<CiCheckRun> failing = matching.stream()
                    .filter(RemoteCiHealingService::isFailingRun)
                    .toList();
                if (failing.isEmpty()) {
                    return new PollOutcome(CiCheckStatus.PASSED, List.of());
                }
                return new PollOutcome(CiCheckStatus.FAILED, failing);
            }
            if (!clock.instant().isBefore(deadline)) {
                return new PollOutcome(CiCheckStatus.TIMED_OUT, List.of());
            }
            sleeper.accept(pollInterval);
        }
    }

    private String collectFailureLogs(
        GitHubCoordinate coord,
        String token,
        List<CiCheckRun> failingRuns,
        Path worktreePath
    ) {
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(failingRuns.size(), 3);
        for (int i = 0; i < limit; i++) {
            CiCheckRun candidate = failingRuns.get(i);
            CiCheckRun enriched = ciGateway.fetchFailingCheckRunWithLog(coord, token, candidate, worktreePath);
            sb.append("### Failing CI Job: ").append(enriched.name())
                .append(" (conclusion=").append(enriched.conclusion()).append(")\n")
                .append(enriched.logExcerpt())
                .append('\n');
        }
        return sb.toString();
    }

    private static List<CiCheckRun> filterCheckRuns(List<CiCheckRun> checkRuns, Predicate<String> jobNameFilter) {
        if (checkRuns.isEmpty()) {
            return List.of();
        }
        List<CiCheckRun> matched = new ArrayList<>();
        for (CiCheckRun item : checkRuns) {
            if (!item.name().isBlank() && jobNameFilter.test(item.name())) {
                matched.add(item);
            }
        }
        return matched;
    }

    private static boolean isFailingRun(CiCheckRun item) {
        if (item.conclusion().isBlank()) {
            return true;
        }
        String lower = item.conclusion().toLowerCase(Locale.ROOT);
        if (FAILING_CONCLUSIONS.contains(lower)) {
            return true;
        }
        return !PASSING_CONCLUSIONS.contains(lower);
    }

    private Consumer<UiEvent> uiEventSink() {
        return Objects.nonNull(uiEvents) ? uiEvents::fire : _ -> {};
    }

    private static Pattern compileFilterPattern(String regex) {
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("Invalid CI job-filter-regex: " + regex, e);
        }
    }
}
