package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.AdrContextRetriever;
import guru.thomasweber.devagent.cognitive.LoopCircuitBreaker;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.model.CiCheckRun;
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.DeliveryDuration;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.tool.CodeWorkspaceTools;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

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

    @Inject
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
        this.ciGateway = Objects.requireNonNullElseGet(ciGateway, GitHubCiGateway::new);
        this.remediationAiService = remediationAiService;
        this.adrRetriever = Objects.requireNonNullElseGet(adrRetriever, AdrContextRetriever::new);
        this.branchPublisher = Objects.requireNonNullElseGet(
            branchPublisher,
            () -> new VerifiedBranchPublisher(new GitWorktreeService())
        );
        this.circuitBreaker = Objects.requireNonNullElseGet(circuitBreaker, LoopCircuitBreaker::new);
        this.clock = Objects.requireNonNullElseGet(clock, Clock::systemUTC);
        this.sleeper = Objects.requireNonNullElse(sleeper, PollingBackoff::sleepSafely);
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record CiHealingRequest(
        Path repoRoot,
        Path worktreePath,
        GitHubCoordinate coordinate,
        String token,
        String taskId,
        String branch,
        String headSha,
        String baseCommit,
        String rulesContext,
        String targetDir,
        DevAgentConfig.DeliveryConfig deliveryConfig,
        DevAgentConfig.BudgetConfig budgetConfig
    ) {
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record CiHealingResult(
        CiCheckStatus status,
        String headSha,
        int turnsUsed,
        String summary
    ) {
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

        String currentSha = request.headSha();
        int turnsUsed = 0;

        while (true) {
            PollOutcome poll = pollCheckRunsUntilDone(
                request.coordinate(), request.token(), currentSha, jobNameFilter, timeout, pollInterval
            );
            if (poll.status() == CiCheckStatus.PASSED) {
                return buildResult(CiCheckStatus.PASSED, currentSha, turnsUsed, "All remote CI checks passed.");
            }
            if (poll.status() == CiCheckStatus.TIMED_OUT) {
                return buildResult(CiCheckStatus.TIMED_OUT, currentSha, turnsUsed, "Timed out waiting for remote CI checks on " + currentSha);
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

    private record ContinueHealing(int turnsUsed, String nextSha) implements TurnOutcome {}

    private record TerminalHealing(CiHealingResult result) implements TurnOutcome {}

    private TurnOutcome executeHealingTurn(
        CiHealingRequest request,
        List<CiCheckRun> failingRuns,
        String currentSha,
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
        CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            remediationAiService.remediateCiFailure(enrichedFailure, request.rulesContext(), formattedAdrs)
        );

        int maxTurns = Math.max(0, request.budgetConfig().maxSelfHealingRetries());
        VerifiedBranchPublisher.VerificationOutcome commitOutcome = branchPublisher.verifyCommitAndPush(
            request.worktreePath(),
            request.targetDir(),
            currentSha,
            formattedAdrs,
            "fix(ci): resolve remote build failure (attempt " + attemptNumber + ")",
            request.branch()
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
        String updatedSha = branchPublisher.resolveCurrentCommit(request.worktreePath());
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

    private static CiHealingResult buildResult(CiCheckStatus status, String headSha, int turnsUsed, String summary) {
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
        String headSha,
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
            CiCheckRun enriched = Objects.requireNonNullElse(
                ciGateway.fetchFailingCheckRunWithLog(coord, token, candidate, worktreePath),
                candidate
            );
            sb.append("### Failing CI Job: ").append(enriched.name())
                .append(" (conclusion=").append(enriched.conclusion()).append(")\n")
                .append(Objects.requireNonNullElse(enriched.logExcerpt(), ""))
                .append('\n');
        }
        return sb.toString();
    }

    private static List<CiCheckRun> filterCheckRuns(List<CiCheckRun> checkRuns, Predicate<String> jobNameFilter) {
        if (isNull(checkRuns) || checkRuns.isEmpty()) {
            return List.of();
        }
        List<CiCheckRun> matched = new ArrayList<>();
        for (CiCheckRun item : checkRuns) {
            if (nonNull(item.name()) && jobNameFilter.test(item.name())) {
                matched.add(item);
            }
        }
        return matched;
    }

    private static boolean isFailingRun(CiCheckRun item) {
        if (isNull(item.conclusion()) || item.conclusion().isBlank()) {
            return true;
        }
        String lower = item.conclusion().toLowerCase(Locale.ROOT);
        if (FAILING_CONCLUSIONS.contains(lower)) {
            return true;
        }
        return !PASSING_CONCLUSIONS.contains(lower);
    }

    private static Pattern compileFilterPattern(String regex) {
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("Invalid CI job-filter-regex: " + regex, e);
        }
    }
}
