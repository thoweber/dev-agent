package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.AdrContextRetriever;
import guru.thomasweber.devagent.cognitive.LoopCircuitBreaker;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.SonarIssue;
import guru.thomasweber.devagent.model.SonarQualityGateResult;
import guru.thomasweber.devagent.tool.CodeWorkspaceTools;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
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
    private final BackendBuildService backendBuildService;
    private final RemoteRemediationAiService remediationAiService;
    private final AdrContextRetriever adrRetriever;
    private final VerifiedBranchPublisher branchPublisher;
    private final RemoteCiHealingService ciHealingService;
    private final LoopCircuitBreaker circuitBreaker;
    private final SecretRedactionFilter secretFilter;
    private final Consumer<Duration> sleeper;

    @Inject
    public SonarCloudRemediationService(
        SonarCloudGateway sonarGateway,
        BackendBuildService backendBuildService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        RemoteCiHealingService ciHealingService,
        LoopCircuitBreaker circuitBreaker,
        SecretRedactionFilter secretFilter
    ) {
        this(
            sonarGateway,
            backendBuildService,
            remediationAiService,
            adrRetriever,
            branchPublisher,
            ciHealingService,
            circuitBreaker,
            secretFilter,
            PollingBackoff::sleepSafely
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
            null,
            null,
            secretFilter,
            sleeper
        );
    }

    public SonarCloudRemediationService(
        SonarCloudGateway sonarGateway,
        BackendBuildService backendBuildService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        RemoteCiHealingService ciHealingService,
        LoopCircuitBreaker circuitBreaker,
        SecretRedactionFilter secretFilter,
        Consumer<Duration> sleeper
    ) {
        this.sonarGateway = Objects.requireNonNullElseGet(sonarGateway, SonarCloudGateway::new);
        this.backendBuildService = backendBuildService;
        this.remediationAiService = remediationAiService;
        this.adrRetriever = Objects.requireNonNullElseGet(adrRetriever, AdrContextRetriever::new);
        this.branchPublisher = Objects.requireNonNullElseGet(
            branchPublisher,
            () -> new VerifiedBranchPublisher(null, new GitWorktreeService())
        );
        this.ciHealingService = ciHealingService;
        this.circuitBreaker = circuitBreaker;
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
        this.sleeper = Objects.requireNonNullElse(sleeper, PollingBackoff::sleepSafely);
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record SonarRemediationRequest(
        Path repoRoot,
        Path worktreePath,
        GitHubCoordinate coordinate,
        String githubToken,
        String taskId,
        PullRequestRef pullRequest,
        String branch,
        String headSha,
        String baseCommit,
        String rulesContext,
        String targetDir,
        String sonarToken,
        DevAgentConfig.DeliveryConfig deliveryConfig,
        DevAgentConfig.BudgetConfig budgetConfig
    ) {
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record SonarRemediationResult(
        boolean passed,
        boolean skipped,
        int fixesApplied,
        String headSha,
        String status,
        String summary
    ) {
    }

    public SonarRemediationResult remediateIfNeeded(SonarRemediationRequest request) {
        DevAgentConfig.DeliveryConfig.SonarConfig sonarConfig = request.deliveryConfig().sonar();
        if (!sonarConfig.enabled()) {
            return SonarRemediationResult.builder()
                .passed(true)
                .skipped(true)
                .fixesApplied(0)
                .headSha(request.headSha())
                .status("SKIPPED")
                .summary("SonarCloud remediation disabled.")
                .build();
        }
        String projectKey = resolveProjectKey(sonarConfig, request.worktreePath());
        if (isNull(projectKey) || projectKey.isBlank()) {
            return SonarRemediationResult.builder()
                .passed(true)
                .skipped(true)
                .fixesApplied(0)
                .headSha(request.headSha())
                .status("SKIPPED")
                .summary("SonarCloud project key not configured; skipping.")
                .build();
        }

        int maxTurns = Math.max(0, request.budgetConfig().maxSelfHealingRetries());
        String currentSha = request.headSha();
        int fixesApplied = 0;

        while (true) {
            SonarQualityGateResult gate = pollUntilGateAnalyzed(
                sonarConfig.hostUrl(), request.sonarToken(), projectKey, request.pullRequest().number()
            );
            String gateStatus = gate.status();
            if ("OK".equalsIgnoreCase(gateStatus)) {
                return SonarRemediationResult.builder()
                    .passed(true)
                    .skipped(false)
                    .fixesApplied(fixesApplied)
                    .headSha(currentSha)
                    .status("OK")
                    .summary("SonarCloud Quality Gate passed (OK).")
                    .build();
            }
            if (fixesApplied >= maxTurns) {
                return SonarRemediationResult.builder()
                    .passed(false)
                    .skipped(false)
                    .fixesApplied(fixesApplied)
                    .headSha(currentSha)
                    .status(gateStatus)
                    .summary("SonarCloud Quality Gate failed with status " + gateStatus)
                    .build();
            }

            List<SonarIssue> issues = gate.issues();
            if (issues.isEmpty()) {
                return SonarRemediationResult.builder()
                    .passed(false)
                    .skipped(false)
                    .fixesApplied(fixesApplied)
                    .headSha(currentSha)
                    .status(gateStatus)
                    .summary("SonarCloud Quality Gate reported " + gateStatus + " with no open issues.")
                    .build();
            }

            String issueSummary = formatIssues(issues);
            if (nonNull(circuitBreaker)) {
                LoopAction action = circuitBreaker.recordFailure(resolveTaskId(request), issueSummary, request.worktreePath());
                if (action == LoopAction.TRIP_AND_HALT) {
                    return SonarRemediationResult.builder()
                        .passed(false)
                        .skipped(false)
                        .fixesApplied(fixesApplied)
                        .headSha(currentSha)
                        .status(gateStatus)
                        .summary("LoopCircuitBreaker tripped during SonarCloud remediation.")
                        .build();
                }
                if (action == LoopAction.ROLLBACK_AND_PIVOT) {
                    issueSummary = "CIRCUIT BREAKER PIVOT WARNING: Previous Sonar fix oscillated. Try a different approach.\n"
                        + issueSummary;
                }
            }

            List<ArchitecturalRecord> adrs = adrRetriever.retrieveTopAdrs(request.repoRoot(), issueSummary, 4);
            String formattedAdrs = adrRetriever.formatAdrs(adrs);
            String finalSummary = issueSummary;
            CodeWorkspaceTools.runInRemoteRemediationScope(() ->
                remediationAiService.remediateSonarIssues(finalSummary, request.rulesContext(), formattedAdrs)
            );

            fixesApplied++;
            String commitMsg = buildSonarCommitMessage(issues);
            VerifiedBranchPublisher.VerificationOutcome commitOutcome = branchPublisher.verifyCommitAndPush(
                request.worktreePath(),
                request.targetDir(),
                currentSha,
                formattedAdrs,
                commitMsg,
                request.branch()
            );
            if (commitOutcome == VerifiedBranchPublisher.VerificationOutcome.REJECTED_ROLLED_BACK) {
                if (fixesApplied >= maxTurns) {
                    return SonarRemediationResult.builder()
                        .passed(false)
                        .skipped(false)
                        .fixesApplied(fixesApplied)
                        .headSha(currentSha)
                        .status(gateStatus)
                        .summary("Local verification or ArchitectGatekeeper rejected SonarCloud fix.")
                        .build();
                }
                continue;
            }
            if (commitOutcome == VerifiedBranchPublisher.VerificationOutcome.NO_CHANGES) {
                return SonarRemediationResult.builder()
                    .passed(false)
                    .skipped(false)
                    .fixesApplied(fixesApplied)
                    .headSha(currentSha)
                    .status(gateStatus)
                    .summary("SonarCloud remediation produced no workspace changes.")
                    .build();
            }
            currentSha = branchPublisher.resolveCurrentCommit(request.worktreePath());
            if (nonNull(circuitBreaker)) {
                circuitBreaker.recordSuccess(resolveTaskId(request));
            }
            if (nonNull(ciHealingService) && nonNull(request.coordinate()) && request.deliveryConfig().ci().enabled()) {
                RemoteCiHealingService.CiHealingResult postPushCi = ciHealingService.pollAndHeal(
                    RemoteCiHealingService.CiHealingRequest.builder()
                        .repoRoot(request.repoRoot())
                        .worktreePath(request.worktreePath())
                        .coordinate(request.coordinate())
                        .token(request.githubToken())
                        .taskId(resolveTaskId(request))
                        .branch(request.branch())
                        .headSha(currentSha)
                        .baseCommit(request.baseCommit())
                        .rulesContext(request.rulesContext())
                        .targetDir(request.targetDir())
                        .deliveryConfig(request.deliveryConfig())
                        .budgetConfig(request.budgetConfig())
                        .build()
                );
                if (postPushCi.status() != CiCheckStatus.PASSED) {
                    return SonarRemediationResult.builder()
                        .passed(false)
                        .skipped(false)
                        .fixesApplied(fixesApplied)
                        .headSha(postPushCi.headSha())
                        .status("ERROR")
                        .summary(postPushCi.summary())
                        .build();
                }
                currentSha = postPushCi.headSha();
            } else {
                sleeper.accept(POLL_SLEEP);
            }
        }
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
            if (nonNull(item.rule()) && !item.rule().isBlank()) {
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

    private String resolveProjectKey(DevAgentConfig.DeliveryConfig.SonarConfig sonarConfig, Path worktreePath) {
        String configuredKey = sonarConfig.projectKey().map(String::trim).orElse("");
        if (!configuredKey.isBlank()) {
            return configuredKey;
        }
        if (isNull(backendBuildService) || isNull(worktreePath)) {
            return null;
        }
        return backendBuildService.resolveSonarProjectKey(worktreePath).orElse(null);
    }

    private static String resolveTaskId(SonarRemediationRequest request) {
        if (nonNull(request.taskId()) && !request.taskId().isBlank()) {
            return request.taskId();
        }
        return "sonar-" + request.pullRequest().number();
    }
}
