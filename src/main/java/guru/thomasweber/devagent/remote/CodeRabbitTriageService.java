package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.AdrContextRetriever;
import guru.thomasweber.devagent.cognitive.CodeRabbitTriageAiService;
import guru.thomasweber.devagent.cognitive.LlmTelemetryRecorder;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CommitMessage;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.model.DeliveryDuration;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.ReviewComment;
import guru.thomasweber.devagent.model.ReviewThread;
import guru.thomasweber.devagent.model.ReviewTriageAction;
import guru.thomasweber.devagent.model.ReviewTriageDecision;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.tool.CodeWorkspaceTools;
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
import org.jboss.logging.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Objects;
import java.util.function.Consumer;


/**
 * Automated CodeRabbit Pull Request review triage state machine:
 * delegates GraphQL/REST transport to {@link CodeRabbitGraphQlGateway} (ADR-014),
 * enforces Human Developer Override (while distinguishing automated dev-agent replies on user PATs),
 * enforces Bot Ping-Pong Cap, performs 3-way AI classification using {@link AdrContextRetriever},
 * verifies and rolls back failed fixes via {@link VerifiedBranchPublisher},
 * and resolves handled threads via GraphQL Node IDs (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class CodeRabbitTriageService {

    private static final Logger LOG = Logger.getLogger(CodeRabbitTriageService.class);
    static final String AUTOMATED_REPLY_MARKER = "<!-- dev-agent-automated-reply -->";
    private static final int MAX_STARTUP_GRACE_POLLS = 1;

    private final CodeRabbitGraphQlGateway gateway;
    private final CodeRabbitTriageAiService triageAiService;
    private final RemoteRemediationAiService remediationAiService;
    private final AdrContextRetriever adrRetriever;
    private final VerifiedBranchPublisher branchPublisher;
    private final SecretRedactionFilter secretFilter;
    private final PollingBackoff pollingBackoff;
    private final @Nullable Event<UiEvent> uiEvents;

    @Inject
    public CodeRabbitTriageService(
        CodeRabbitGraphQlGateway gateway,
        CodeRabbitTriageAiService triageAiService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        SecretRedactionFilter secretFilter,
        Event<UiEvent> uiEvents
    ) {
        this.gateway = gateway;
        this.triageAiService = triageAiService;
        this.remediationAiService = remediationAiService;
        this.adrRetriever = adrRetriever;
        this.branchPublisher = branchPublisher;
        this.secretFilter = secretFilter;
        this.pollingBackoff = PollingBackoff.systemDefault();
        this.uiEvents = uiEvents;
    }

    public CodeRabbitTriageService(
        CodeRabbitGraphQlGateway gateway,
        CodeRabbitTriageAiService triageAiService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        SecretRedactionFilter secretFilter
    ) {
        this(
            gateway,
            triageAiService,
            remediationAiService,
            adrRetriever,
            branchPublisher,
            secretFilter,
            PollingBackoff.systemDefault()
        );
    }

    public CodeRabbitTriageService(
        RemoteClientFactory clientFactory,
        CodeRabbitTriageAiService triageAiService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        SecretRedactionFilter secretFilter,
        PollingBackoff pollingBackoff
    ) {
        this(
            new CodeRabbitGraphQlGateway(clientFactory, secretFilter),
            triageAiService,
            remediationAiService,
            adrRetriever,
            branchPublisher,
            secretFilter,
            pollingBackoff
        );
    }

    public CodeRabbitTriageService(
        CodeRabbitGraphQlGateway gateway,
        CodeRabbitTriageAiService triageAiService,
        RemoteRemediationAiService remediationAiService,
        AdrContextRetriever adrRetriever,
        VerifiedBranchPublisher branchPublisher,
        SecretRedactionFilter secretFilter,
        PollingBackoff pollingBackoff
    ) {
        this.gateway = gateway;
        this.triageAiService = triageAiService;
        this.remediationAiService = remediationAiService;
        this.adrRetriever = adrRetriever;
        this.branchPublisher = branchPublisher;
        this.secretFilter = secretFilter;
        this.pollingBackoff = pollingBackoff;
        this.uiEvents = null;
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record CodeRabbitTriageRequest(
        Path repoRoot,
        Path worktreePath,
        TaskId taskId,
        GitHubCoordinate coordinate,
        String token,
        PullRequestRef pullRequest,
        BranchName branch,
        CommitSha headSha,
        String rulesContext,
        TargetDir targetDir,
        DevAgentConfig.DeliveryConfig deliveryConfig
    ) {
        public static CodeRabbitTriageRequestBuilder builder() {
            return new CodeRabbitTriageRequestBuilder()
                .targetDir(TargetDir.DEFAULT);
        }
    }

    @RegisterForReflection
    @Getter
    @Accessors(fluent = true)
    @EqualsAndHashCode
    @ToString
    @Builder(toBuilder = true)
    public static final class CodeRabbitTriageResult {

        private final int resolvedThreads;
        private final int deferredHumanThreads;
        private final boolean pushedCommit;
        private final boolean humanInterventionRequired;
        private final @Nullable CommitSha headSha;
        private final String summary;

        @SuppressWarnings("java:S1144")
        private CodeRabbitTriageResult(
            int resolvedThreads,
            int deferredHumanThreads,
            boolean pushedCommit,
            boolean humanInterventionRequired,
            @Nullable CommitSha headSha,
            String summary
        ) {
            this.resolvedThreads = resolvedThreads;
            this.deferredHumanThreads = deferredHumanThreads;
            this.pushedCommit = pushedCommit;
            this.humanInterventionRequired = humanInterventionRequired;
            this.headSha = headSha;
            this.summary = summary;
        }

        public Optional<CommitSha> headSha() {
            return Optional.ofNullable(headSha);
        }

        public static CodeRabbitTriageResultBuilder builder() {
            return new CodeRabbitTriageResultBuilder()
                .summary("");
        }
    }

    private static final class TriageRunState {
        int resolvedCount;
        int deferredCount;
        boolean pushedCommit;
        boolean humanInterventionRequired;
        CommitSha currentSha;

        TriageRunState(CommitSha initialSha) {
            this.currentSha = initialSha;
        }
    }

    public CodeRabbitTriageResult triageReviews(CodeRabbitTriageRequest request) {
        DevAgentConfig.DeliveryConfig.CoderabbitConfig crConfig = request.deliveryConfig().coderabbit();
        if (!crConfig.enabled()) {
            return CodeRabbitTriageResult.builder()
                .resolvedThreads(0)
                .deferredHumanThreads(0)
                .pushedCommit(false)
                .humanInterventionRequired(false)
                .headSha(request.headSha())
                .summary("CodeRabbit triage disabled.")
                .build();
        }

        Duration pollTimeout = DeliveryDuration.parse(crConfig.pollTimeout(), Duration.ofMinutes(10));
        Duration pollInterval = DeliveryDuration.parse(crConfig.pollInterval(), Duration.ofSeconds(20));
        waitForCodeRabbitCompletion(
            request.coordinate(),
            request.token(),
            request.pullRequest().number(),
            request.headSha(),
            pollTimeout,
            pollInterval
        );
        List<ReviewThread> threads = gateway.fetchAllReviewThreads(
            request.coordinate(),
            request.token(),
            request.pullRequest().number()
        );

        int maxBotTurns = Math.max(1, crConfig.maxBotTurns());
        TriageRunState runState = new TriageRunState(request.headSha());
        for (ReviewThread thread : threads) {
            processThread(request, thread, maxBotTurns, runState);
        }

        return CodeRabbitTriageResult.builder()
            .resolvedThreads(runState.resolvedCount)
            .deferredHumanThreads(runState.deferredCount)
            .pushedCommit(runState.pushedCommit)
            .humanInterventionRequired(runState.humanInterventionRequired)
            .headSha(runState.currentSha)
            .summary("CodeRabbit triage complete: resolved=" + runState.resolvedCount + ", deferred=" + runState.deferredCount)
            .build();
    }

    private void processThread(
        CodeRabbitTriageRequest request,
        ReviewThread thread,
        int maxBotTurns,
        TriageRunState runState
    ) {
        if (thread.resolved()) {
            return;
        }
        if (hasHumanParticipant(thread)) {
            runState.deferredCount++;
            runState.humanInterventionRequired = true;
            LOG.infof("Human developer override on thread %s; halting automation for this thread.", thread.threadId());
            return;
        }
        if (exceedsBotPingPongLimit(thread, maxBotTurns)) {
            runState.deferredCount++;
            runState.humanInterventionRequired = true;
            LOG.infof("Bot ping-pong cap (%d) reached on thread %s; deferring to human.", maxBotTurns, thread.threadId());
            return;
        }

        String threadContext = formatThreadForAi(thread);
        String queryText = Objects.toString(thread.path(), "") + " " + threadContext;
        List<ArchitecturalRecord> adrs = adrRetriever.retrieveTopAdrs(request.repoRoot(), queryText, 4);
        String formattedAdrs = adrRetriever.formatAdrs(adrs);
        ReviewTriageDecision decision = Objects.requireNonNullElseGet(
            LlmTelemetryRecorder.runWithCostTelemetry(
                request.taskId(),
                CognitivePhase.REMEDIATION,
                "triage",
                uiEventSink(),
                () -> triageAiService.classify(threadContext, formattedAdrs)
            ),
            () -> ReviewTriageDecision.builder().build()
        );
        executeTriageAction(request, thread, threadContext, formattedAdrs, decision, decision.action(), runState);
    }

    private void executeTriageAction(
        CodeRabbitTriageRequest request,
        ReviewThread thread,
        String threadContext,
        String formattedAdrs,
        ReviewTriageDecision decision,
        ReviewTriageAction action,
        TriageRunState runState
    ) {
        switch (action) {
            case ACCEPT_AND_FIX -> applyFixAndResolve(request, thread, threadContext, formattedAdrs, decision, runState);
            case REBUT_WITH_ADR -> {
                String rebuttal = appendAutomatedMarker(buildAdrRebuttal(decision));
                gateway.replyAndResolveThread(request.coordinate(), request.token(), thread.threadId(), rebuttal);
                runState.resolvedCount++;
            }
            case DISMISS -> {
                String dismissal = appendAutomatedMarker(buildReply(decision, "Dismissed automated finding."));
                gateway.replyAndResolveThread(request.coordinate(), request.token(), thread.threadId(), dismissal);
                runState.resolvedCount++;
            }
            case DEFER_TO_HUMAN -> {
                runState.deferredCount++;
                runState.humanInterventionRequired = true;
            }
        }
    }

    private void applyFixAndResolve(
        CodeRabbitTriageRequest request,
        ReviewThread thread,
        String threadContext,
        String formattedAdrs,
        ReviewTriageDecision decision,
        TriageRunState runState
    ) {
        LlmTelemetryRecorder.runWithCostTelemetry(
            request.taskId(),
            CognitivePhase.REMEDIATION,
            "remediation",
            uiEventSink(),
            () -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
                remediationAiService.applyReviewFix(threadContext, request.rulesContext(), formattedAdrs)
            )
        );
        VerifiedBranchPublisher.VerificationOutcome commitOutcome = branchPublisher.verifyCommitAndPush(
            VerifiedBranchPublisher.PublishRequest.builder()
                .worktreePath(request.worktreePath())
                .targetDir(request.targetDir())
                .currentSha(runState.currentSha)
                .formattedAdrs(formattedAdrs)
                .commitMessage(CommitMessage.of(buildReviewCommitMessage(thread)))
                .branch(request.branch())
                .build()
        );
        if (commitOutcome == VerifiedBranchPublisher.VerificationOutcome.COMMITTED_AND_PUSHED) {
            runState.currentSha = branchPublisher.resolveCurrentCommit(request.worktreePath());
            runState.pushedCommit = true;
            String reply = appendAutomatedMarker(buildReply(decision, "Applied code fix and verified locally."));
            gateway.replyAndResolveThread(request.coordinate(), request.token(), thread.threadId(), reply);
            runState.resolvedCount++;
            return;
        }
        runState.deferredCount++;
        runState.humanInterventionRequired = true;
    }

    private void waitForCodeRabbitCompletion(
        GitHubCoordinate coord,
        String token,
        long prNumber,
        CommitSha headSha,
        Duration timeout,
        Duration pollInterval
    ) {
        Instant deadline = pollingBackoff.now().plus(timeout);
        int undetectedPolls = 0;
        while (pollingBackoff.now().isBefore(deadline)) {
            CodeRabbitGraphQlGateway.CodeRabbitPresenceState state = gateway.inspectPresence(coord, token, prNumber, headSha);
            if (state == CodeRabbitGraphQlGateway.CodeRabbitPresenceState.COMPLETED) {
                return;
            }
            if (state == CodeRabbitGraphQlGateway.CodeRabbitPresenceState.NOT_DETECTED) {
                if (undetectedPolls >= MAX_STARTUP_GRACE_POLLS) {
                    return;
                }
                undetectedPolls++;
            }
            pollingBackoff.sleep(pollInterval);
        }
    }

    private static boolean hasHumanParticipant(ReviewThread thread) {
        return thread.comments().stream().anyMatch(comment -> !isAutomatedComment(comment));
    }

    private static boolean isAutomatedComment(ReviewComment comment) {
        if (comment.botAuthor()) {
            return true;
        }
        return comment.body().contains(AUTOMATED_REPLY_MARKER);
    }

    private static boolean exceedsBotPingPongLimit(ReviewThread thread, int maxBotTurns) {
        int replyCount = Math.max(0, thread.comments().size() - 1);
        int thresholdReplies = Math.max(1, maxBotTurns * 2);
        return replyCount >= thresholdReplies;
    }

    private String formatThreadForAi(ReviewThread thread) {
        StringBuilder sb = new StringBuilder();
        sb.append("File: ").append(Objects.toString(thread.path(), ""))
            .append(" Line: ").append(formatThreadLine(thread))
            .append('\n');
        for (ReviewComment c : thread.comments()) {
            sb.append("[").append(c.authorLogin()).append("]: ").append(c.body()).append('\n');
        }
        return secretFilter.sanitize(sb.toString()).value();
    }

    private static String formatThreadLine(ReviewThread thread) {
        if (thread.line() > 0) {
            return String.valueOf(thread.line());
        }
        if (thread.originalLine() > 0) {
            return String.valueOf(thread.originalLine());
        }
        return "?";
    }

    private Consumer<UiEvent> uiEventSink() {
        return Objects.nonNull(uiEvents) ? uiEvents::fire : _ -> {};
    }

    private static String appendAutomatedMarker(String reply) {
        if (reply.contains(AUTOMATED_REPLY_MARKER)) {
            return reply;
        }
        return reply + "\n\n" + AUTOMATED_REPLY_MARKER;
    }

    private static String buildReviewCommitMessage(ReviewThread thread) {
        String path = Objects.toString(thread.path(), "workspace");
        int slashIdx = path.lastIndexOf('/');
        String fileName = path;
        if (slashIdx >= 0) {
            fileName = path.substring(slashIdx + 1);
        }
        if (fileName.isBlank()) {
            fileName = "workspace";
        }
        return "fix(review): address review finding in " + fileName;
    }

    private static String buildReply(ReviewTriageDecision decision, String fallback) {
        if (!decision.replyBody().isBlank()) {
            return decision.replyBody().trim();
        }
        return fallback;
    }

    private static String buildAdrRebuttal(ReviewTriageDecision decision) {
        String base = buildReply(decision, "Pattern is governed by project Architecture Decision Record.");
        if (!decision.citedAdrId().isBlank()) {
            String adrId = decision.citedAdrId().trim();
            if (!base.contains(adrId)) {
                return "[" + adrId + "] " + base;
            }
        }
        return base;
    }
}
