package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.workspace.WorkspaceRulesLoader;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;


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
        this.gitWorktreeService = gitWorktreeService;
        this.remoteResolver = remoteResolver;
        this.credentialsResolver = credentialsResolver;
        this.draftPullRequestService = draftPullRequestService;
        this.ciHealingService = ciHealingService;
        this.sonarRemediationService = sonarRemediationService;
        this.codeRabbitTriageService = codeRabbitTriageService;
        this.rulesLoader = rulesLoader;
        this.phaseTracker = phaseTracker;
        this.configLoader = configLoader;
    }

    @RegisterForReflection
    @Getter
    @Accessors(fluent = true)
    @EqualsAndHashCode
    @ToString
    @Builder(toBuilder = true)
    public static final class DeliveryRequest {

        private final Path repoRoot;
        private final Path worktreePath;
        private final WorktreeState state;
        private final String instruction;
        private final @Nullable CommitSha baseCommit;
        private final TargetDir targetDir;
        private final boolean offline;
        private final @Nullable DevAgentConfig config;

        @SuppressWarnings({"java:S107", "java:S1144"})
        private DeliveryRequest(
            Path repoRoot,
            Path worktreePath,
            WorktreeState state,
            String instruction,
            @Nullable CommitSha baseCommit,
            TargetDir targetDir,
            boolean offline,
            @Nullable DevAgentConfig config
        ) {
            this.repoRoot = Objects.requireNonNull(repoRoot, "repoRoot must not be null");
            this.worktreePath = Objects.requireNonNull(worktreePath, "worktreePath must not be null");
            this.state = Objects.requireNonNull(state, "state must not be null");
            this.instruction = instruction;
            this.baseCommit = baseCommit;
            this.targetDir = targetDir;
            this.offline = offline;
            this.config = config;
        }

        public static DeliveryRequestBuilder builder() {
            return new DeliveryRequestBuilder().targetDir(TargetDir.DEFAULT);
        }

        public Optional<CommitSha> baseCommit() {
            return Optional.ofNullable(baseCommit);
        }

        public Optional<DevAgentConfig> config() {
            return Optional.ofNullable(config);
        }
    }

    @RegisterForReflection
    @Getter
    @Accessors(fluent = true)
    @Builder(toBuilder = true)
    private static final class DeliveryContext {

        private final Path repoRoot;
        private final Path worktreePath;
        private final GitHubCoordinate coordinate;
        private final String token;
        private final WorktreeState state;
        private final BranchName branch;
        private final String rulesContext;
        private final @Nullable CommitSha baseCommit;
        private final TargetDir targetDir;
        private final DevAgentConfig config;

        @SuppressWarnings({"java:S107", "java:S1144"})
        private DeliveryContext(
            Path repoRoot,
            Path worktreePath,
            GitHubCoordinate coordinate,
            String token,
            WorktreeState state,
            BranchName branch,
            String rulesContext,
            @Nullable CommitSha baseCommit,
            TargetDir targetDir,
            DevAgentConfig config
        ) {
            this.repoRoot = repoRoot;
            this.worktreePath = worktreePath;
            this.coordinate = coordinate;
            this.token = token;
            this.state = state;
            this.branch = branch;
            this.rulesContext = rulesContext;
            this.baseCommit = baseCommit;
            this.targetDir = targetDir;
            this.config = config;
        }

        private Optional<CommitSha> baseCommit() {
            return Optional.ofNullable(baseCommit);
        }
    }

    private sealed interface PreparationOutcome permits Prepared, Skipped {}

    private record Prepared(DeliveryContext context) implements PreparationOutcome {}

    private record Skipped(RemoteDeliveryOutcome skipOutcome) implements PreparationOutcome {}

    public RemoteDeliveryOutcome deliver(DeliveryRequest request) {
        DeliveryContext ctx;
        switch (prepareDelivery(request)) {
            case Skipped(var skipOutcome) -> {
                return skipOutcome;
            }
            case Prepared(var prepared) -> ctx = prepared;
        }
        phaseTracker.emitPhase(ctx.repoRoot(), ctx.state(), "PR_OPENING", "Pushing branch and opening Pull Request");
        gitWorktreeService.commitChanges(ctx.worktreePath(), "feat(" + ctx.state().taskId() + "): implement task changes");
        gitWorktreeService.pushBranch(ctx.worktreePath(), ctx.branch().value());
        CommitSha initialPrSha = CommitSha.of(gitWorktreeService.resolveCurrentCommit(ctx.worktreePath()));
        CommitSha headSha = initialPrSha;

        PullRequestRef pr = draftPullRequestService.ensureDraftPullRequest(
            DraftPullRequestService.DraftPrRequest.builder()
                .coord(ctx.coordinate())
                .token(ctx.token())
                .headBranch(ctx.branch())
                .githubConfig(ctx.config().delivery().github())
                .taskId(ctx.state().taskId())
                .story(request.instruction())
                .build()
        );

        phaseTracker.emitPhase(ctx.repoRoot(), ctx.state(), "CI_POLLING", "Polling remote CI checks for PR #" + pr.number());
        RemoteCiHealingService.CiHealingResult ciResult = runCiCheck(ctx, headSha);
        if (ciResult.status() != CiCheckStatus.PASSED) {
            return failedOutcome(pr, FailureMetrics.builder()
                .ciTurns(ciResult.turnsUsed())
                .initialPrSha(initialPrSha)
                .finalCommitSha(ciResult.headSha().orElse(headSha))
                .build(), ciResult.summary());
        }
        headSha = ciResult.headSha().orElse(headSha);
        int totalCiTurns = ciResult.turnsUsed();

        phaseTracker.emitPhase(ctx.repoRoot(), ctx.state(), "SONAR_REMEDIATION", "Auditing SonarCloud Quality Gate for PR #" + pr.number());
        String sonarToken = credentialsResolver.resolveSonarToken().orElse("");
        SonarCloudRemediationService.SonarRemediationResult sonarResult = runSonarCheck(ctx, pr, headSha, sonarToken);
        if (!sonarResult.passed()) {
            return failedOutcome(pr, FailureMetrics.builder()
                .ciTurns(totalCiTurns)
                .sonarFixes(sonarResult.fixesApplied())
                .initialPrSha(initialPrSha)
                .finalCommitSha(sonarResult.headSha().orElse(headSha))
                .build(), sonarResult.summary());
        }
        int totalSonarFixes = sonarResult.fixesApplied();
        CommitSha sonarSha = sonarResult.headSha().orElse(headSha);
        if (totalSonarFixes > 0 && !Objects.equals(sonarSha, headSha)) {
            headSha = sonarSha;
            RemoteCiHealingService.CiHealingResult postSonarCi = runCiCheck(ctx, headSha);
            totalCiTurns += postSonarCi.turnsUsed();
            if (postSonarCi.status() != CiCheckStatus.PASSED) {
                return failedOutcome(pr, FailureMetrics.builder()
                    .ciTurns(totalCiTurns)
                    .sonarFixes(totalSonarFixes)
                    .initialPrSha(initialPrSha)
                    .finalCommitSha(postSonarCi.headSha().orElse(headSha))
                    .build(), postSonarCi.summary());
            }
            headSha = postSonarCi.headSha().orElse(headSha);
        }

        return runCodeRabbitAndFinalize(ctx, pr, initialPrSha, headSha, sonarToken, totalCiTurns, totalSonarFixes);
    }

    private PreparationOutcome prepareDelivery(DeliveryRequest request) {
        if (request.offline()) {
            return new Skipped(skipped("Offline mode enabled (--offline); skipping remote delivery."));
        }
        Path repoRoot = request.repoRoot();
        if (!gitWorktreeService.isGitRepository(repoRoot) || !gitWorktreeService.hasRemote(repoRoot, "origin")) {
            return new Skipped(skipped("No Git origin remote configured; skipping remote delivery."));
        }
        DevAgentConfig config = request.config().orElseGet(() -> configLoader.loadForWorkspace(repoRoot));
        Optional<GitHubCoordinate> coordOpt = remoteResolver.resolve(repoRoot, config.delivery().github());
        if (coordOpt.isEmpty()) {
            return new Skipped(skipped("Origin remote is not a configured GitHub repository."));
        }
        Optional<String> tokenOpt = credentialsResolver.resolveGitHubToken();
        if (tokenOpt.isEmpty()) {
            return new Skipped(skipped("GITHUB_TOKEN/GH_TOKEN not set; skipping remote delivery."));
        }
        WorktreeState state = request.state();
        DeliveryContext context = DeliveryContext.builder()
            .repoRoot(repoRoot)
            .worktreePath(request.worktreePath())
            .coordinate(coordOpt.get())
            .token(tokenOpt.get())
            .state(state)
            .branch(state.branch())
            .rulesContext(rulesLoader.loadRulesContext(repoRoot))
            .baseCommit(request.baseCommit().orElse(null))
            .targetDir(request.targetDir())
            .config(config)
            .build();
        return new Prepared(context);
    }

    private RemoteDeliveryOutcome runCodeRabbitAndFinalize(
        DeliveryContext ctx,
        PullRequestRef pr,
        CommitSha initialPrSha,
        CommitSha headSha,
        String sonarToken,
        int initialCiTurns,
        int initialSonarFixes
    ) {
        phaseTracker.emitPhase(ctx.repoRoot(), ctx.state(), "CODERABBIT_TRIAGE", "Triaging CodeRabbit review threads on PR #" + pr.number());
        CodeRabbitTriageService.CodeRabbitTriageResult triageResult = codeRabbitTriageService.triageReviews(
            CodeRabbitTriageService.CodeRabbitTriageRequest.builder()
                .repoRoot(ctx.repoRoot())
                .worktreePath(ctx.worktreePath())
                .taskId(ctx.state().taskId())
                .coordinate(ctx.coordinate())
                .token(ctx.token())
                .pullRequest(pr)
                .branch(ctx.branch())
                .headSha(headSha)
                .rulesContext(ctx.rulesContext())
                .targetDir(ctx.targetDir())
                .deliveryConfig(ctx.config().delivery())
                .build()
        );
        int totalCiTurns = initialCiTurns;
        int totalSonarFixes = initialSonarFixes;
        CommitSha finalCommitSha = headSha;
        if (triageResult.pushedCommit()) {
            CommitSha nextSha = triageResult.headSha().orElse(headSha);
            RemoteCiHealingService.CiHealingResult postReviewCi = runCiCheck(ctx, nextSha);
            totalCiTurns += postReviewCi.turnsUsed();
            finalCommitSha = postReviewCi.headSha().orElse(nextSha);
            if (postReviewCi.status() != CiCheckStatus.PASSED) {
                return failedOutcome(
                    pr,
                    FailureMetrics.builder()
                        .ciTurns(totalCiTurns)
                        .sonarFixes(totalSonarFixes)
                        .resolvedThreads(triageResult.resolvedThreads())
                        .deferredThreads(triageResult.deferredHumanThreads())
                        .initialPrSha(initialPrSha)
                        .finalCommitSha(finalCommitSha)
                        .build(),
                    postReviewCi.summary()
                );
            }
            if (ctx.config().delivery().sonar().enabled()) {
                SonarCloudRemediationService.SonarRemediationResult postReviewSonar = runSonarCheck(
                    ctx, pr, finalCommitSha, sonarToken
                );
                totalSonarFixes += postReviewSonar.fixesApplied();
                finalCommitSha = postReviewSonar.headSha().orElse(finalCommitSha);
                if (!postReviewSonar.passed()) {
                    return failedOutcome(
                        pr,
                        FailureMetrics.builder()
                            .ciTurns(totalCiTurns)
                            .sonarFixes(totalSonarFixes)
                            .resolvedThreads(triageResult.resolvedThreads())
                            .deferredThreads(triageResult.deferredHumanThreads())
                            .initialPrSha(initialPrSha)
                            .finalCommitSha(finalCommitSha)
                            .build(),
                        postReviewSonar.summary()
                    );
                }
            }
        }

        PullRequestRef effectivePr = pr;
        boolean promoted = false;
        if (!triageResult.humanInterventionRequired()) {
            promoted = draftPullRequestService.promoteToReadyForReview(ctx.coordinate(), ctx.token(), effectivePr);
            if (promoted) {
                effectivePr = effectivePr.toBuilder().draft(false).build();
                phaseTracker.emitPhase(ctx.repoRoot(), ctx.state(), "PR_PROMOTED", "Promoted PR #" + effectivePr.number() + " to Ready for Review");
            }
        }

        int triageTurn = 0;
        if (triageResult.pushedCommit()) {
            triageTurn = 1;
        }
        int totalRemoteTurns = totalCiTurns + totalSonarFixes + triageTurn;
        List<String> triggerSources = buildTriggerSources(totalCiTurns, totalSonarFixes, triageResult);
        String summary = buildSuccessSummary(
            effectivePr, totalCiTurns, totalSonarFixes, triageResult.resolvedThreads(), triageResult.deferredHumanThreads(), triageResult.humanInterventionRequired()
        );
        return RemoteDeliveryOutcome.builder()
            .executed(true)
            .skipped(false)
            .pullRequest(effectivePr)
            .deliverySucceeded(true)
            .promotedReady(promoted)
            .humanInterventionRequired(triageResult.humanInterventionRequired())
            .ciRemediationTurns(totalCiTurns)
            .sonarFixesApplied(totalSonarFixes)
            .resolvedThreads(triageResult.resolvedThreads())
            .deferredHumanThreads(triageResult.deferredHumanThreads())
            .initialPrSha(initialPrSha)
            .finalCommitSha(finalCommitSha)
            .remoteRemediationTurns(totalRemoteTurns)
            .triggerSources(triggerSources)
            .summaryMessage(summary)
            .build();
    }

    private RemoteCiHealingService.CiHealingResult runCiCheck(DeliveryContext ctx, CommitSha headSha) {
        return ciHealingService.pollAndHeal(
            RemoteCiHealingService.CiHealingRequest.builder()
                .repoRoot(ctx.repoRoot())
                .worktreePath(ctx.worktreePath())
                .coordinate(ctx.coordinate())
                .token(ctx.token())
                .taskId(ctx.state().taskId())
                .branch(ctx.branch())
                .headSha(headSha)
                .baseCommit(ctx.baseCommit().orElse(null))
                .rulesContext(ctx.rulesContext())
                .targetDir(ctx.targetDir())
                .deliveryConfig(ctx.config().delivery())
                .budgetConfig(ctx.config().budget())
                .build()
        );
    }

    private SonarCloudRemediationService.SonarRemediationResult runSonarCheck(
        DeliveryContext ctx,
        PullRequestRef pr,
        CommitSha headSha,
        String sonarToken
    ) {
        return sonarRemediationService.remediateIfNeeded(
            SonarCloudRemediationService.SonarRemediationRequest.builder()
                .repoRoot(ctx.repoRoot())
                .worktreePath(ctx.worktreePath())
                .coordinate(ctx.coordinate())
                .githubToken(ctx.token())
                .taskId(ctx.state().taskId())
                .pullRequest(pr)
                .branch(ctx.branch())
                .headSha(headSha)
                .baseCommit(ctx.baseCommit().orElse(null))
                .rulesContext(ctx.rulesContext())
                .targetDir(ctx.targetDir())
                .sonarToken(sonarToken)
                .deliveryConfig(ctx.config().delivery())
                .budgetConfig(ctx.config().budget())
                .build()
        );
    }

    @Builder(toBuilder = true)
    private record FailureMetrics(
        int ciTurns,
        int sonarFixes,
        int resolvedThreads,
        int deferredThreads,
        CommitSha initialPrSha,
        CommitSha finalCommitSha
    ) {}

    private static RemoteDeliveryOutcome failedOutcome(
        PullRequestRef pr,
        FailureMetrics metrics,
        String summary
    ) {
        int triageTurn = 0;
        if (metrics.resolvedThreads() > 0 || metrics.deferredThreads() > 0) {
            triageTurn = 1;
        }
        int remoteTurns = metrics.ciTurns() + metrics.sonarFixes() + triageTurn;
        return RemoteDeliveryOutcome.builder()
            .executed(true)
            .skipped(false)
            .pullRequest(pr)
            .deliverySucceeded(false)
            .promotedReady(false)
            .humanInterventionRequired(true)
            .ciRemediationTurns(metrics.ciTurns())
            .sonarFixesApplied(metrics.sonarFixes())
            .resolvedThreads(metrics.resolvedThreads())
            .deferredHumanThreads(metrics.deferredThreads())
            .initialPrSha(metrics.initialPrSha())
            .finalCommitSha(metrics.finalCommitSha())
            .remoteRemediationTurns(remoteTurns)
            .triggerSources(buildTriggerSources(metrics.ciTurns(), metrics.sonarFixes()))
            .summaryMessage(summary)
            .build();
    }

    private static List<String> buildTriggerSources(int ciTurns, int sonarFixes) {
        Set<String> sources = new LinkedHashSet<>();
        if (ciTurns > 0) {
            sources.add("REMOTE_CI");
        }
        if (sonarFixes > 0) {
            sources.add("SONAR");
        }
        return List.copyOf(sources);
    }

    private static List<String> buildTriggerSources(
        int ciTurns,
        int sonarFixes,
        CodeRabbitTriageService.CodeRabbitTriageResult triageResult
    ) {
        Set<String> sources = new LinkedHashSet<>(buildTriggerSources(ciTurns, sonarFixes));
        if (triageResult.pushedCommit() || triageResult.resolvedThreads() > 0) {
            sources.add("CODERABBIT");
        }
        if (triageResult.humanInterventionRequired()) {
            sources.add("HUMAN_OVERRIDE");
        }
        return List.copyOf(sources);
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
