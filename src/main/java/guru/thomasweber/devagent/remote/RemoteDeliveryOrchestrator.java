package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.WorkspaceRulesLoader;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;

/**
 * Coordinates the automated remote delivery lifecycle inside an isolated worktree:
 * pushes feature branch, opens Draft PR, orchestrates CI and SonarCloud healing,
 * runs CodeRabbit triage and post-review verification, promotes clean Draft PRs to Ready
 * for Review, and yields cleanly to the maintainer without ever merging (Directive 18, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class RemoteDeliveryOrchestrator {

    private final GitWorktreeService gitWorktreeService;
    private final GitHubRemoteResolver remoteResolver;
    private final RemoteCredentialsResolver credentialsResolver;
    private final DraftPullRequestService draftPullRequestService;
    private final RemoteCiHealingService ciHealingService;
    private final SonarCloudRemediationService sonarRemediationService;
    private final CodeRabbitTriageService codeRabbitTriageService;
    private final WorkspaceRulesLoader rulesLoader;
    private final RemotePhaseTracker phaseTracker;
    private final DevAgentConfigLoader configLoader;

    @Inject
    public RemoteDeliveryOrchestrator(
        GitWorktreeService gitWorktreeService,
        GitHubRemoteResolver remoteResolver,
        RemoteCredentialsResolver credentialsResolver,
        DraftPullRequestService draftPullRequestService,
        RemoteCiHealingService ciHealingService,
        SonarCloudRemediationService sonarRemediationService,
        CodeRabbitTriageService codeRabbitTriageService,
        WorkspaceRulesLoader rulesLoader,
        RemotePhaseTracker phaseTracker,
        DevAgentConfigLoader configLoader
    ) {
        this.gitWorktreeService = Objects.requireNonNullElseGet(gitWorktreeService, GitWorktreeService::new);
        this.remoteResolver = Objects.requireNonNullElseGet(remoteResolver, GitHubRemoteResolver::new);
        this.credentialsResolver = Objects.requireNonNullElseGet(credentialsResolver, RemoteCredentialsResolver::new);
        this.draftPullRequestService = draftPullRequestService;
        this.ciHealingService = ciHealingService;
        this.sonarRemediationService = sonarRemediationService;
        this.codeRabbitTriageService = codeRabbitTriageService;
        this.rulesLoader = Objects.requireNonNullElseGet(rulesLoader, WorkspaceRulesLoader::new);
        this.phaseTracker = Objects.requireNonNullElseGet(phaseTracker, RemotePhaseTracker::new);
        this.configLoader = Objects.requireNonNullElseGet(configLoader, DevAgentConfigLoader::new);
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record DeliveryRequest(
        Path repoRoot,
        Path worktreePath,
        WorktreeState state,
        String instruction,
        String baseCommit,
        String targetDir,
        boolean offline,
        DevAgentConfig config
    ) {
    }

    public RemoteDeliveryOutcome deliver(DeliveryRequest request) {
        if (isNull(request) || request.offline()) {
            return skipped("Offline mode enabled (--offline); skipping remote delivery.");
        }
        Path repoRoot = request.repoRoot();
        Path worktreePath = request.worktreePath();
        if (!gitWorktreeService.isGitRepository(repoRoot) || !gitWorktreeService.hasRemote(repoRoot, "origin")) {
            return skipped("No Git origin remote configured; skipping remote delivery.");
        }

        DevAgentConfig config = Objects.requireNonNullElseGet(request.config(), () -> configLoader.loadForWorkspace(repoRoot));
        Optional<GitHubCoordinate> coordOpt = remoteResolver.resolve(repoRoot, config.delivery().github());
        if (coordOpt.isEmpty()) {
            return skipped("Origin remote is not a configured GitHub repository.");
        }
        Optional<String> tokenOpt = credentialsResolver.resolveGitHubToken();
        if (tokenOpt.isEmpty()) {
            return skipped("GITHUB_TOKEN/GH_TOKEN not set; skipping remote delivery.");
        }

        GitHubCoordinate coord = coordOpt.get();
        String token = tokenOpt.get();
        WorktreeState state = request.state();
        String branch = state.branch();
        String rulesContext = rulesLoader.loadRulesContext(repoRoot);

        phaseTracker.emitPhase(repoRoot, state, "PR_OPENING", "Pushing branch and opening Pull Request");
        gitWorktreeService.commitChanges(worktreePath, "feat(" + state.taskId() + "): implement task changes");
        gitWorktreeService.pushBranch(worktreePath, branch);
        String headSha = gitWorktreeService.resolveCurrentCommit(worktreePath);

        PullRequestRef pr = draftPullRequestService.ensureDraftPullRequest(
            coord, token, branch, config.delivery().github(), state.taskId(), request.instruction()
        );

        phaseTracker.emitPhase(repoRoot, state, "CI_POLLING", "Polling remote CI checks for PR #" + pr.number());
        RemoteCiHealingService.CiHealingResult ciResult = runCiCheck(request, coord, token, headSha, rulesContext, config);
        if (ciResult.status() != CiCheckStatus.PASSED) {
            return failedOutcome(pr, true, ciResult.turnsUsed(), 0, 0, 0, ciResult.summary());
        }
        headSha = ciResult.headSha();
        int totalCiTurns = ciResult.turnsUsed();

        phaseTracker.emitPhase(repoRoot, state, "SONAR_REMEDIATION", "Auditing SonarCloud Quality Gate for PR #" + pr.number());
        String sonarToken = credentialsResolver.resolveSonarToken().orElse(null);
        SonarCloudRemediationService.SonarRemediationResult sonarResult = runSonarCheck(
            request, coord, token, pr, headSha, rulesContext, sonarToken, config
        );
        if (!sonarResult.passed()) {
            return failedOutcome(pr, true, totalCiTurns, sonarResult.fixesApplied(), 0, 0, sonarResult.summary());
        }
        int totalSonarFixes = sonarResult.fixesApplied();
        if (totalSonarFixes > 0 && !Objects.equals(sonarResult.headSha(), headSha)) {
            headSha = Objects.requireNonNullElse(sonarResult.headSha(), headSha);
            RemoteCiHealingService.CiHealingResult postSonarCi = runCiCheck(request, coord, token, headSha, rulesContext, config);
            totalCiTurns += postSonarCi.turnsUsed();
            if (postSonarCi.status() != CiCheckStatus.PASSED) {
                return failedOutcome(pr, true, totalCiTurns, totalSonarFixes, 0, 0, postSonarCi.summary());
            }
            headSha = postSonarCi.headSha();
        }

        phaseTracker.emitPhase(repoRoot, state, "CODERABBIT_TRIAGE", "Triaging CodeRabbit review threads on PR #" + pr.number());
        CodeRabbitTriageService.CodeRabbitTriageResult triageResult = codeRabbitTriageService.triageReviews(
            CodeRabbitTriageService.CodeRabbitTriageRequest.builder()
                .repoRoot(repoRoot)
                .worktreePath(worktreePath)
                .coordinate(coord)
                .token(token)
                .pullRequest(pr)
                .branch(branch)
                .headSha(headSha)
                .rulesContext(rulesContext)
                .targetDir(request.targetDir())
                .deliveryConfig(config.delivery())
                .build()
        );
        if (triageResult.pushedCommit()) {
            headSha = Objects.requireNonNullElse(triageResult.headSha(), headSha);
            RemoteCiHealingService.CiHealingResult postReviewCi = runCiCheck(request, coord, token, headSha, rulesContext, config);
            totalCiTurns += postReviewCi.turnsUsed();
            if (postReviewCi.status() != CiCheckStatus.PASSED) {
                return failedOutcome(
                    pr,
                    true,
                    totalCiTurns,
                    totalSonarFixes,
                    triageResult.resolvedThreads(),
                    triageResult.deferredHumanThreads(),
                    postReviewCi.summary()
                );
            }
            headSha = postReviewCi.headSha();

            if (config.delivery().sonar().enabled()) {
                SonarCloudRemediationService.SonarRemediationResult postReviewSonar = runSonarCheck(
                    request, coord, token, pr, headSha, rulesContext, sonarToken, config
                );
                totalSonarFixes += postReviewSonar.fixesApplied();
                if (!postReviewSonar.passed()) {
                    return failedOutcome(
                        pr,
                        true,
                        totalCiTurns,
                        totalSonarFixes,
                        triageResult.resolvedThreads(),
                        triageResult.deferredHumanThreads(),
                        postReviewSonar.summary()
                    );
                }
            }
        }

        boolean promoted = false;
        if (!triageResult.humanInterventionRequired()) {
            promoted = draftPullRequestService.promoteToReadyForReview(coord, token, pr);
            if (promoted) {
                pr = pr.toBuilder().draft(false).build();
                phaseTracker.emitPhase(repoRoot, state, "PR_PROMOTED", "Promoted PR #" + pr.number() + " to Ready for Review");
            }
        }

        String summary = buildSuccessSummary(
            pr, totalCiTurns, totalSonarFixes, triageResult.resolvedThreads(), triageResult.deferredHumanThreads(), triageResult.humanInterventionRequired()
        );
        return RemoteDeliveryOutcome.builder()
            .executed(true)
            .skipped(false)
            .pullRequest(pr)
            .deliverySucceeded(true)
            .promotedReady(promoted)
            .humanInterventionRequired(triageResult.humanInterventionRequired())
            .ciRemediationTurns(totalCiTurns)
            .sonarFixesApplied(totalSonarFixes)
            .resolvedThreads(triageResult.resolvedThreads())
            .deferredHumanThreads(triageResult.deferredHumanThreads())
            .summaryMessage(summary)
            .build();
    }

    private RemoteCiHealingService.CiHealingResult runCiCheck(
        DeliveryRequest request,
        GitHubCoordinate coord,
        String token,
        String headSha,
        String rulesContext,
        DevAgentConfig config
    ) {
        return ciHealingService.pollAndHeal(
            RemoteCiHealingService.CiHealingRequest.builder()
                .repoRoot(request.repoRoot())
                .worktreePath(request.worktreePath())
                .coordinate(coord)
                .token(token)
                .taskId(request.state().taskId())
                .branch(request.state().branch())
                .headSha(headSha)
                .baseCommit(request.baseCommit())
                .rulesContext(rulesContext)
                .targetDir(request.targetDir())
                .deliveryConfig(config.delivery())
                .budgetConfig(config.budget())
                .build()
        );
    }

    private SonarCloudRemediationService.SonarRemediationResult runSonarCheck(
        DeliveryRequest request,
        GitHubCoordinate coord,
        String token,
        PullRequestRef pr,
        String headSha,
        String rulesContext,
        String sonarToken,
        DevAgentConfig config
    ) {
        return sonarRemediationService.remediateIfNeeded(
            SonarCloudRemediationService.SonarRemediationRequest.builder()
                .repoRoot(request.repoRoot())
                .worktreePath(request.worktreePath())
                .coordinate(coord)
                .githubToken(token)
                .taskId(request.state().taskId())
                .pullRequest(pr)
                .branch(request.state().branch())
                .headSha(headSha)
                .baseCommit(request.baseCommit())
                .rulesContext(rulesContext)
                .targetDir(request.targetDir())
                .sonarToken(sonarToken)
                .deliveryConfig(config.delivery())
                .budgetConfig(config.budget())
                .build()
        );
    }

    private static RemoteDeliveryOutcome failedOutcome(
        PullRequestRef pr,
        boolean humanInterventionRequired,
        int ciTurns,
        int sonarFixes,
        int resolvedThreads,
        int deferredThreads,
        String summary
    ) {
        return RemoteDeliveryOutcome.builder()
            .executed(true)
            .skipped(false)
            .pullRequest(pr)
            .deliverySucceeded(false)
            .promotedReady(false)
            .humanInterventionRequired(humanInterventionRequired)
            .ciRemediationTurns(ciTurns)
            .sonarFixesApplied(sonarFixes)
            .resolvedThreads(resolvedThreads)
            .deferredHumanThreads(deferredThreads)
            .summaryMessage(summary)
            .build();
    }

    private static String buildSuccessSummary(
        PullRequestRef pr,
        int ciTurns,
        int sonarFixes,
        int resolvedThreads,
        int deferredThreads,
        boolean humanInterventionRequired
    ) {
        String stateNote = "awaiting human review and merge";
        if (humanInterventionRequired && pr.draft()) {
            stateNote = "held in Draft awaiting human intervention";
        }
        return "PR #" + pr.number() + " (" + pr.url() + ") " + stateNote + "; "
            + "CI turns=" + ciTurns
            + ", Sonar fixes=" + sonarFixes
            + ", resolved threads=" + resolvedThreads
            + ", deferred threads=" + deferredThreads;
    }

    private static RemoteDeliveryOutcome skipped(String reason) {
        return RemoteDeliveryOutcome.builder()
            .executed(false)
            .skipped(true)
            .skipReason(reason)
            .deliverySucceeded(true)
            .promotedReady(false)
            .humanInterventionRequired(false)
            .summaryMessage(reason)
            .build();
    }
}
