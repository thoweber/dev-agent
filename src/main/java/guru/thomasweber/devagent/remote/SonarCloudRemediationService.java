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
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.SonarIssue;
import guru.thomasweber.devagent.model.SonarQualityGateResult;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.tool.CodeWorkspaceTools;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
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
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;


/**
 * Queries SonarCloud Quality Gate status and open PR issues via {@link SonarCloudGateway},
 * resolves project keys via {@link BackendBuildService} SPI (ADR-002), synthesizes fixes inside
 * the scoped remediation sandbox, verifies locally via {@link VerifiedBranchPublisher}, waits for
 * post-push CI analysis, and pushes {@code fix(sonar): resolve <rule-id>} commits (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class SonarCloudRemediationService {

    private static final Duration POLL_SLEEP = Duration.ofSeconds(15);
    private static final int MAX_PENDING_POLLS = 5;

    private final SonarCloudGateway sonarGateway;
    private final @Nullable BackendBuildService backendBuildService;
    private final RemoteRemediationAiService remediationAiService;
    private final AdrContextRetriever adrRetriever;
    private final VerifiedBranchPublisher branchPublisher;
    private final @Nullable RemoteCiHealingService ciHealingService;
    private final @Nullable LoopCircuitBreaker circuitBreaker;
    private final SecretRedactionFilter secretFilter;
    private final Consumer<Duration> sleeper;
    private final Consumer<UiEvent> uiEventSink;

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record RemediationGuards(
        RemoteCiHealingService ciHealingService,
        LoopCircuitBreaker circuitBreaker,
        SecretRedactionFilter secretFilter,
        Consumer<Duration> sleeper,
        Consumer<UiEvent> uiEventSink
    ) {
    }

    @Inject
    public SonarCloudRemediationService(
        SonarCloudGateway sonarGateway,
        BackendBuildService backendBuildService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        RemoteCiHealingService ciHealingService,
        LoopCircuitBreaker circuitBreaker,
        SecretRedactionFilter secretFilter,
        Event<UiEvent> uiEvents
    ) {
        this(
            sonarGateway,
            backendBuildService,
            remediationAiService,
            adrRetriever,
            branchPublisher,
            RemediationGuards.builder()
                .ciHealingService(ciHealingService)
                .circuitBreaker(circuitBreaker)
                .secretFilter(secretFilter)
                .sleeper(PollingBackoff::sleepSafely)
                .uiEventSink(uiEvents::fire)
                .build()
        );
    }

    public SonarCloudRemediationService(
        RemoteClientFactory clientFactory,
        BackendBuildService backendBuildService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        SecretRedactionFilter secretFilter,
        Consumer<Duration> sleeper
    ) {
        this(
            new SonarCloudGateway(clientFactory),
            backendBuildService,
            remediationAiService,
            adrRetriever,
            branchPublisher,
            RemediationGuards.builder()
                .secretFilter(secretFilter)
                .sleeper(sleeper)
                .build()
        );
    }

    public SonarCloudRemediationService(
        SonarCloudGateway sonarGateway,
        BackendBuildService backendBuildService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        RemediationGuards guards
    ) {
        RemediationGuards effective = Objects.requireNonNullElseGet(guards, () -> RemediationGuards.builder().build());
        this.sonarGateway = sonarGateway;
        this.backendBuildService = backendBuildService;
        this.remediationAiService = remediationAiService;
        this.adrRetriever = adrRetriever;
        this.branchPublisher = branchPublisher;
        this.ciHealingService = effective.ciHealingService();
        this.circuitBreaker = effective.circuitBreaker();
        this.secretFilter = Objects.requireNonNullElseGet(effective.secretFilter(), SecretRedactionFilter::new);
        this.sleeper = Objects.requireNonNullElse(effective.sleeper(), PollingBackoff::sleepSafely);
        this.uiEventSink = Objects.requireNonNullElse(effective.uiEventSink(), _ -> {});
    }

    @RegisterForReflection
    @Getter
    @Accessors(fluent = true)
    @EqualsAndHashCode
    @ToString
    @Builder(toBuilder = true)
    public static final class SonarRemediationRequest {

        private final Path repoRoot;
        private final Path worktreePath;
        private final GitHubCoordinate coordinate;
        private final String githubToken;
        private final TaskId taskId;
        private final PullRequestRef pullRequest;
        private final BranchName branch;
        private final CommitSha headSha;
        private final @Nullable CommitSha baseCommit;
        private final String rulesContext;
        private final TargetDir targetDir;
        private final String sonarToken;
        private final DevAgentConfig.DeliveryConfig deliveryConfig;
        private final DevAgentConfig.BudgetConfig budgetConfig;

        @SuppressWarnings({"java:S107", "java:S1144"})
        private SonarRemediationRequest(
            Path repoRoot,
            Path worktreePath,
            GitHubCoordinate coordinate,
            String githubToken,
            TaskId taskId,
            PullRequestRef pullRequest,
            BranchName branch,
            CommitSha headSha,
            @Nullable CommitSha baseCommit,
            String rulesContext,
            TargetDir targetDir,
            String sonarToken,
            DevAgentConfig.DeliveryConfig deliveryConfig,
            DevAgentConfig.BudgetConfig budgetConfig
        ) {
            this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot must not be null");
            this.worktreePath = Objects.requireNonNull(worktreePath, "worktreePath must not be null");
            this.coordinate = Objects.requireNonNull(coordinate, "coordinate must not be null");
            this.githubToken = githubToken;
            this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
            this.pullRequest = Objects.requireNonNull(pullRequest, "pullRequest must not be null");
            this.branch = Objects.requireNonNull(branch, "branch must not be null");
            this.headSha = Objects.requireNonNull(headSha, "headSha must not be null");
            this.baseCommit = baseCommit;
            this.rulesContext = rulesContext;
            this.targetDir = Objects.requireNonNull(targetDir, "targetDir must not be null");
            this.sonarToken = sonarToken;
            this.deliveryConfig = Objects.requireNonNull(deliveryConfig, "deliveryConfig must not be null");
            this.budgetConfig = Objects.requireNonNull(budgetConfig, "budgetConfig must not be null");
        }

        public static SonarRemediationRequestBuilder builder() {
            return new SonarRemediationRequestBuilder().targetDir(TargetDir.DEFAULT);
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
    public static final class SonarRemediationResult {

        private final boolean passed;
        private final boolean skipped;
        private final int fixesApplied;
        private final @Nullable CommitSha headSha;
        private final String status;
        private final String summary;

        @SuppressWarnings("java:S1144")
        private SonarRemediationResult(
            boolean passed,
            boolean skipped,
            int fixesApplied,
            @Nullable CommitSha headSha,
            String status,
            String summary
        ) {
            this.passed = passed;
            this.skipped = skipped;
            this.fixesApplied = fixesApplied;
            this.headSha = headSha;
            this.status = status;
            this.summary = summary;
        }

        public Optional<CommitSha> headSha() {
            return Optional.ofNullable(headSha);
        }

        public static SonarRemediationResultBuilder builder() {
            return new SonarRemediationResultBuilder()
                .status("")
                .summary("");
        }
    }

    public SonarRemediationResult remediateIfNeeded(SonarRemediationRequest request) {
        DevAgentConfig.DeliveryConfig.SonarConfig sonarConfig = request.deliveryConfig().sonar();
        if (!sonarConfig.enabled()) {
            return skippedResult(request.headSha(), "SonarCloud remediation disabled.");
        }
        Optional<String> projectKeyOpt = resolveProjectKey(sonarConfig, request.worktreePath());
        if (projectKeyOpt.isEmpty()) {
            return skippedResult(request.headSha(), "SonarCloud project key not configured; skipping.");
        }
        String projectKey = projectKeyOpt.get();

        int maxTurns = Math.max(0, request.budgetConfig().maxSelfHealingRetries());
        CommitSha currentSha = request.headSha();
        int fixesApplied = 0;

        while (true) {
            SonarQualityGateResult gate = pollUntilGateAnalyzed(
                sonarConfig.hostUrl(), request.sonarToken(), projectKey, request.pullRequest().number()
            );
            String gateStatus = gate.status();
            if ("OK".equalsIgnoreCase(gateStatus)) {
                return passedResult(fixesApplied, currentSha);
            }
            if (fixesApplied >= maxTurns) {
                return failedResult(fixesApplied, currentSha, gateStatus, "SonarCloud Quality Gate failed with status " + gateStatus);
            }
            if (gate.issues().isEmpty()) {
                return failedResult(
                    fixesApplied, currentSha, gateStatus,
                    "SonarCloud Quality Gate reported " + gateStatus + " with no open issues."
                );
            }

            switch (executeSonarFixTurn(request, gate, currentSha, fixesApplied, maxTurns)) {
                case TerminalSonar(var result) -> {
                    return result;
                }
                case ContinueSonar(var updatedFixes, var nextSha) -> {
                    fixesApplied = updatedFixes;
                    currentSha = nextSha;
                }
            }
        }
    }

    private sealed interface SonarTurnOutcome permits ContinueSonar, TerminalSonar {}

    private record ContinueSonar(int fixesApplied, CommitSha nextSha) implements SonarTurnOutcome {}

    private record TerminalSonar(SonarRemediationResult result) implements SonarTurnOutcome {}

    private SonarTurnOutcome executeSonarFixTurn(
        SonarRemediationRequest request,
        SonarQualityGateResult gate,
        CommitSha currentSha,
        int fixesAppliedBefore,
        int maxTurns
    ) {
        String gateStatus = gate.status();
        String issueSummary = formatIssues(gate.issues());
        Optional<String> enrichedSummaryOpt = applyCircuitBreaker(request, issueSummary);
        if (enrichedSummaryOpt.isEmpty()) {
            return new TerminalSonar(
                failedResult(fixesAppliedBefore, currentSha, gateStatus, "LoopCircuitBreaker tripped during SonarCloud remediation.")
            );
        }
        String enrichedSummary = enrichedSummaryOpt.get();

        List<ArchitecturalRecord> adrs = adrRetriever.retrieveTopAdrs(request.repoRoot(), enrichedSummary, 4);
        String formattedAdrs = adrRetriever.formatAdrs(adrs);
        LlmTelemetryRecorder.runWithCostTelemetry(
            request.taskId(),
            CognitivePhase.REMEDIATION,
            "remediation",
            uiEventSink,
            () -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
                remediationAiService.remediateSonarIssues(enrichedSummary, request.rulesContext(), formattedAdrs)
            )
        );

        int fixesApplied = fixesAppliedBefore + 1;
        VerifiedBranchPublisher.VerificationOutcome commitOutcome = branchPublisher.verifyCommitAndPush(
            VerifiedBranchPublisher.PublishRequest.builder()
                .worktreePath(request.worktreePath())
                .targetDir(request.targetDir())
                .currentSha(currentSha)
                .formattedAdrs(formattedAdrs)
                .commitMessage(CommitMessage.of(buildSonarCommitMessage(gate.issues())))
                .branch(request.branch())
                .taskId(request.taskId())
                .build()
        );
        if (commitOutcome == VerifiedBranchPublisher.VerificationOutcome.REJECTED_ROLLED_BACK) {
            if (fixesApplied >= maxTurns) {
                return new TerminalSonar(
                    failedResult(fixesApplied, currentSha, gateStatus, "Local verification or ArchitectGatekeeper rejected SonarCloud fix.")
                );
            }
            return new ContinueSonar(fixesApplied, currentSha);
        }
        if (commitOutcome == VerifiedBranchPublisher.VerificationOutcome.NO_CHANGES) {
            return new TerminalSonar(
                failedResult(fixesApplied, currentSha, gateStatus, "SonarCloud remediation produced no workspace changes.")
            );
        }

        CommitSha updatedSha = branchPublisher.resolveCurrentCommit(request.worktreePath());
        recordCircuitSuccess(request);
        return handlePostPushVerification(request, updatedSha, fixesApplied);
    }

    private Optional<String> applyCircuitBreaker(SonarRemediationRequest request, String issueSummary) {
        if (isNull(circuitBreaker)) {
            return Optional.of(issueSummary);
        }
        LoopAction action = circuitBreaker.recordFailure(request.taskId(), issueSummary, request.worktreePath());
        if (action == LoopAction.TRIP_AND_HALT) {
            return Optional.empty();
        }
        if (action == LoopAction.ROLLBACK_AND_PIVOT) {
            return Optional.of("CIRCUIT BREAKER PIVOT WARNING: Previous Sonar fix oscillated. Try a different approach.\n" + issueSummary);
        }
        return Optional.of(issueSummary);
    }

    private void recordCircuitSuccess(SonarRemediationRequest request) {
        if (nonNull(circuitBreaker)) {
            circuitBreaker.recordSuccess(request.taskId());
        }
    }

    private SonarTurnOutcome handlePostPushVerification(SonarRemediationRequest request, CommitSha updatedSha, int fixesApplied) {
        if (isNull(ciHealingService) || !request.deliveryConfig().ci().enabled()) {
            sleeper.accept(POLL_SLEEP);
            return new ContinueSonar(fixesApplied, updatedSha);
        }
        RemoteCiHealingService.CiHealingResult postPushCi = ciHealingService.pollAndHeal(
            RemoteCiHealingService.CiHealingRequest.builder()
                .repoRoot(request.repoRoot())
                .worktreePath(request.worktreePath())
                .coordinate(request.coordinate())
                .token(request.githubToken())
                .taskId(request.taskId())
                .branch(request.branch())
                .headSha(updatedSha)
                .baseCommit(request.baseCommit().orElse(null))
                .rulesContext(request.rulesContext())
                .targetDir(request.targetDir())
                .deliveryConfig(request.deliveryConfig())
                .budgetConfig(request.budgetConfig())
                .build()
        );
        if (postPushCi.status() != CiCheckStatus.PASSED) {
            return new TerminalSonar(
                failedResult(fixesApplied, postPushCi.headSha().orElse(updatedSha), "ERROR", postPushCi.summary())
            );
        }
        return new ContinueSonar(fixesApplied, postPushCi.headSha().orElse(updatedSha));
    }

    private static SonarRemediationResult skippedResult(CommitSha headSha, String summary) {
        return SonarRemediationResult.builder()
            .passed(true)
            .skipped(true)
            .fixesApplied(0)
            .headSha(headSha)
            .status("SKIPPED")
            .summary(summary)
            .build();
    }

    private static SonarRemediationResult passedResult(int fixesApplied, CommitSha headSha) {
        return SonarRemediationResult.builder()
            .passed(true)
            .skipped(false)
            .fixesApplied(fixesApplied)
            .headSha(headSha)
            .status("OK")
            .summary("SonarCloud Quality Gate passed (OK).")
            .build();
    }

    private static SonarRemediationResult failedResult(int fixesApplied, CommitSha headSha, String status, String summary) {
        return SonarRemediationResult.builder()
            .passed(false)
            .skipped(false)
            .fixesApplied(fixesApplied)
            .headSha(headSha)
            .status(status)
            .summary(summary)
            .build();
    }

    private SonarQualityGateResult pollUntilGateAnalyzed(
        String hostUrl,
        String sonarToken,
        String projectKey,
        long prNumber
    ) {
        SonarQualityGateResult result = sonarGateway.fetchQualityGateAndIssues(hostUrl, sonarToken, projectKey, prNumber);
        int polls = 0;
        while ("NONE".equalsIgnoreCase(result.status()) && polls < MAX_PENDING_POLLS) {
            sleeper.accept(POLL_SLEEP);
            result = sonarGateway.fetchQualityGateAndIssues(hostUrl, sonarToken, projectKey, prNumber);
            polls++;
        }
        return result;
    }

    private String formatIssues(List<SonarIssue> issues) {
        StringBuilder sb = new StringBuilder();
        int limit = Math.min(issues.size(), 25);
        for (int i = 0; i < limit; i++) {
            SonarIssue item = issues.get(i);
            sb.append("- [").append(item.rule()).append("] (").append(item.severity()).append(") ")
                .append(item.component()).append(":").append(Objects.toString(item.line(), "?"))
                .append(" -> ").append(item.message()).append('\n');
        }
        return secretFilter.sanitize(sb.toString()).value();
    }

    private static String buildSonarCommitMessage(List<SonarIssue> issues) {
        Set<String> rules = new LinkedHashSet<>();
        for (SonarIssue item : issues) {
            if (!item.rule().isBlank()) {
                rules.add(item.rule().trim());
                if (rules.size() >= 3) {
                    break;
                }
            }
        }
        if (rules.isEmpty()) {
            return "fix(sonar): resolve quality gate issues";
        }
        return "fix(sonar): resolve " + String.join(", ", rules);
    }

    private Optional<String> resolveProjectKey(DevAgentConfig.DeliveryConfig.SonarConfig sonarConfig, Path worktreePath) {
        String configuredKey = sonarConfig.projectKey().map(String::trim).orElse("");
        if (!configuredKey.isBlank()) {
            return Optional.of(configuredKey);
        }
        if (isNull(backendBuildService)) {
            return Optional.empty();
        }
        return backendBuildService.resolveSonarProjectKey(worktreePath).filter(key -> !key.isBlank());
    }
}
