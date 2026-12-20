package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import guru.thomasweber.devagent.cognitive.AdrContextRetriever;
import guru.thomasweber.devagent.cognitive.CodeRabbitTriageAiService;
import guru.thomasweber.devagent.cognitive.LlmTelemetryRecorder;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.ReviewTriageAction;
import guru.thomasweber.devagent.model.ReviewTriageDecision;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.ArchitecturalRecordMother;
import guru.thomasweber.devagent.testutil.GitHubCoordinateMother;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.PullRequestRefMother;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import guru.thomasweber.devagent.testutil.ReviewThreadMother;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.Objects.nonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CodeRabbitTriageServiceTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();
    private final ObjectMapper mapper = JacksonTestFixture.objectMapper();

    @Test
    @DisplayName("Given disabled CodeRabbit config - when triageReviews called - then skips cleanly")
    void givenDisabledCodeRabbit_whenTriage_thenSkipsCleanly() {
        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              delivery:
                coderabbit:
                  enabled: false
            """);
        CodeRabbitTriageService service = new CodeRabbitTriageService(
            mock(RemoteClientFactory.class),
            mock(CodeRabbitTriageAiService.class),
            mock(RemoteRemediationAiService.class),
            mock(AdrContextRetriever.class),
            mock(VerifiedBranchPublisher.class),
            new SecretRedactionFilter(),
            new PollingBackoff(Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC), d -> {})
        );

        CodeRabbitTriageService.CodeRabbitTriageResult result = service.triageReviews(createRequest(config));

        assertThat(result.resolvedThreads()).isZero();
        assertThat(result.deferredHumanThreads()).isZero();
        assertThat(result.pushedCommit()).isFalse();
    }

    @Test
    @DisplayName("Given mixed CodeRabbit threads (ACCEPT_AND_FIX, REBUT_WITH_ADR, DISMISS, human override, bot ping-pong cap) - when triageReviews runs - then enforces 3-way actions, human override, and ping-pong limits")
    void givenMixedReviewThreads_whenTriageRuns_thenHandlesThreeWayAndGuards() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        GitHubGraphQlClient graphQlClient = mock(GitHubGraphQlClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(factory.createGitHubGraphQlClient("https://api.github.com/graphql")).thenReturn(graphQlClient);

        when(restClient.listCommitStatuses("Bearer tok", "thoweber", "dev-agent", "sha-1", 100))
            .thenReturn(List.of(new GitHubDtos.CommitStatusResponse("pending", "CodeRabbit", "Review in progress")))
            .thenReturn(List.of(new GitHubDtos.CommitStatusResponse("success", "CodeRabbit", "Review completed")));
        when(restClient.listIssueComments("Bearer tok", "thoweber", "dev-agent", 42L, 100, 1))
            .thenReturn(List.of());

        ObjectNode threadsResponse = buildThreadsGraphQlResponse();
        ObjectNode mutationOk = mapper.createObjectNode();
        mutationOk.putObject("data");
        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && req.query().contains("reviewThreads"))))
            .thenReturn(threadsResponse);
        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && (req.query().contains("addPullRequestReviewThreadReply") || req.query().contains("resolveReviewThread")))))
            .thenReturn(mutationOk);

        CodeRabbitTriageAiService triageAi = mock(CodeRabbitTriageAiService.class);
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Missing null check")), anyString()))
            .thenReturn(ReviewTriageDecision.builder()
                .action(ReviewTriageAction.ACCEPT_AND_FIX)
                .summary("Add null guard")
                .replyBody("Fixed null handling.")
                .targetFilePath("src/App.java")
                .build());
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Use symlink")), anyString()))
            .thenReturn(ReviewTriageDecision.builder()
                .action(ReviewTriageAction.REBUT_WITH_ADR)
                .summary("Symlinks forbidden")
                .replyBody("Repository paths forbid symlinks for CWE-59 containment.")
                .citedAdrId("ADR-003")
                .targetFilePath("src/Path.java")
                .build());
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Nitpick style")), anyString()))
            .thenReturn(ReviewTriageDecision.builder()
                .action(ReviewTriageAction.DISMISS)
                .summary("Stylistic nitpick")
                .replyBody("Formatting is governed by Spotless.")
                .targetFilePath("src/Style.java")
                .build());

        RemoteRemediationAiService remediationAi = mock(RemoteRemediationAiService.class);
        when(remediationAi.applyReviewFix(anyString(), anyString(), anyString())).thenReturn("Applied guard");

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.retrieveTopAdrs(any(), anyString(), anyInt())).thenReturn(List.of(ArchitecturalRecordMother.adr003()));
        when(adrRetriever.formatAdrs(any())).thenReturn("[ADR-003]");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(true);

        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.commitChanges(eq(tempDir), anyString())).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-2");

        CodeRabbitTriageService service = new CodeRabbitTriageService(
            factory, triageAi, remediationAi, adrRetriever,
            new VerifiedBranchPublisher(verifier, worktreeService),
            new SecretRedactionFilter(),
            new PollingBackoff(Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC), d -> {})
        );

        CodeRabbitTriageService.CodeRabbitTriageResult result = service.triageReviews(createRequest(defaultCrConfig(2)));

        assertThat(result.resolvedThreads()).isEqualTo(3);
        assertThat(result.deferredHumanThreads()).isEqualTo(2);
        assertThat(result.humanInterventionRequired()).isTrue();
        assertThat(result.pushedCommit()).isTrue();
        assertThat(result.headSha()).contains(CommitSha.of("sha-2"));

        verify(worktreeService, times(1)).pushBranch(tempDir, "feature/TASK-42");
        ArgumentCaptor<GitHubDtos.GraphQlRequest> replyCaptor = ArgumentCaptor.forClass(GitHubDtos.GraphQlRequest.class);
        verify(graphQlClient, times(7)).execute(eq("Bearer tok"), replyCaptor.capture());
        assertThat(replyCaptor.getAllValues())
            .filteredOn(req -> req.query().contains("addPullRequestReviewThreadReply"))
            .hasSize(3)
            .allSatisfy(req -> assertThat(req.variables().get("body").toString())
                .contains(CodeRabbitTriageService.AUTOMATED_REPLY_MARKER));
        verify(triageAi, times(3)).classify(anyString(), anyString());
    }

    @Test
    @DisplayName("Given previous dev-agent reply authored under user PAT with marker - when triageReviews runs - then does NOT self-trigger human override")
    void givenUserPatAutomatedReplyWithMarker_whenTriageRuns_thenContinuesAutomatedTriage() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        GitHubGraphQlClient graphQlClient = mock(GitHubGraphQlClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(factory.createGitHubGraphQlClient("https://api.github.com/graphql")).thenReturn(graphQlClient);
        when(restClient.listCommitStatuses("Bearer tok", "thoweber", "dev-agent", "sha-1", 100))
            .thenReturn(List.of(new GitHubDtos.CommitStatusResponse("success", "CodeRabbit", "done")));

        ObjectNode page = mapper.createObjectNode();
        ObjectNode conn = page.putObject("data").putObject("repository").putObject("pullRequest").putObject("reviewThreads");
        conn.putObject("pageInfo").put("hasNextPage", false).putNull("endCursor");
        conn.putArray("nodes").add(threadNode("PRRT_PAT", false, "src/Pat.java", List.of(
            commentNode("C1", "coderabbitai[bot]", "Bot", "Consider changing visibility"),
            commentNode("C2", "thoweber", "User", "Per ADR-002 this stays package-private.\n\n" + CodeRabbitTriageService.AUTOMATED_REPLY_MARKER),
            commentNode("C3", "coderabbitai[bot]", "Bot", "Follow-up bot reply")
        )));
        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && req.query().contains("reviewThreads"))))
            .thenReturn(page);
        ObjectNode mutationOk = mapper.createObjectNode();
        mutationOk.putObject("data");
        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && !req.query().contains("reviewThreads"))))
            .thenReturn(mutationOk);

        CodeRabbitTriageAiService triageAi = mock(CodeRabbitTriageAiService.class);
        when(triageAi.classify(anyString(), anyString())).thenReturn(
            ReviewTriageDecision.builder().action(ReviewTriageAction.DISMISS).replyBody("Second bot turn dismissed.").build()
        );
        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");

        CodeRabbitTriageService service = new CodeRabbitTriageService(
            factory, triageAi, mock(RemoteRemediationAiService.class), adrRetriever,
            mock(VerifiedBranchPublisher.class), new SecretRedactionFilter(),
            new PollingBackoff(Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC), d -> {})
        );

        CodeRabbitTriageService.CodeRabbitTriageResult result = service.triageReviews(createRequest(defaultCrConfig(2)));

        assertThat(result.resolvedThreads()).isEqualTo(1);
        assertThat(result.deferredHumanThreads()).isZero();
        assertThat(result.humanInterventionRequired()).isFalse();
        verify(triageAi, times(1)).classify(anyString(), anyString());
    }

    @Test
    @DisplayName("Given paginated threads and nested comments with rejected ACCEPT_AND_FIX - when triageReviews runs - then rolls back dirty edits and defers cleanly")
    void givenPaginatedThreadsAndRejectedFix_whenTriageRuns_thenPaginatesAndRollsBackDirtyWorktree() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        GitHubGraphQlClient graphQlClient = mock(GitHubGraphQlClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(factory.createGitHubGraphQlClient("https://api.github.com/graphql")).thenReturn(graphQlClient);

        when(restClient.listCommitStatuses("Bearer tok", "thoweber", "dev-agent", "sha-1", 100)).thenReturn(List.of());
        when(restClient.listIssueComments("Bearer tok", "thoweber", "dev-agent", 42L, 100, 1))
            .thenReturn(List.of(GitHubDtos.IssueCommentResponse.builder()
                .id(1L).user(new GitHubDtos.UserDto("coderabbitai[bot]", "Bot"))
                .body("Currently processing new changes in this PR").build()))
            .thenReturn(List.of(GitHubDtos.IssueCommentResponse.builder()
                .id(1L).user(new GitHubDtos.UserDto("coderabbitai[bot]", "Bot"))
                .body("Review completed").build()));

        ObjectNode page1 = mapper.createObjectNode();
        ObjectNode conn1 = page1.putObject("data").putObject("repository").putObject("pullRequest").putObject("reviewThreads");
        conn1.putObject("pageInfo").put("hasNextPage", true).put("endCursor", "CUR_1");
        ObjectNode thread1 = threadNode("PRRT_PAGED", false, "src/Paged.java", List.of(
            commentNode("C1", "coderabbitai[bot]", "Bot", "Fix paged issue")
        ));
        ((ObjectNode) thread1.get("comments").get("pageInfo")).put("hasNextPage", true).put("endCursor", "CCUR_1");
        conn1.putArray("nodes").add(thread1);

        ObjectNode nestedResp = mapper.createObjectNode();
        ObjectNode nestedConn = nestedResp.putObject("data").putObject("node").putObject("comments");
        nestedConn.putObject("pageInfo").put("hasNextPage", false).putNull("endCursor");
        ObjectNode nestedComment = commentNode("C1B", "github-actions", "", "Automated follow-up");
        nestedComment.put("createdAt", "not-an-instant");
        nestedConn.putArray("nodes").add(nestedComment);

        ObjectNode page2 = mapper.createObjectNode();
        ObjectNode conn2 = page2.putObject("data").putObject("repository").putObject("pullRequest").putObject("reviewThreads");
        conn2.putObject("pageInfo").put("hasNextPage", false).putNull("endCursor");
        conn2.putArray("nodes").add(threadNode("PRRT_DEFER", false, "src/Defer.java", List.of(
            commentNode("C2", "coderabbitai[bot]", "Bot", "Uncertain suggestion")
        )));

        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && req.query().contains("reviewThreads") && !req.variables().containsKey("cursor"))))
            .thenReturn(page1);
        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && req.query().contains("reviewThreads") && "CUR_1".equals(req.variables().get("cursor")))))
            .thenReturn(page2);
        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && req.query().contains("node(id: $threadId)"))))
            .thenReturn(nestedResp);

        CodeRabbitTriageAiService triageAi = mock(CodeRabbitTriageAiService.class);
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Fix paged issue")), anyString()))
            .thenReturn(ReviewTriageDecision.builder().action(ReviewTriageAction.ACCEPT_AND_FIX).build());
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Uncertain suggestion")), anyString()))
            .thenReturn(null);

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("No ADRs");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(false);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        CodeRabbitTriageService service = new CodeRabbitTriageService(
            factory, triageAi, mock(RemoteRemediationAiService.class), adrRetriever,
            new VerifiedBranchPublisher(verifier, worktreeService), new SecretRedactionFilter(),
            new PollingBackoff(Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC), d -> {})
        );

        CodeRabbitTriageService.CodeRabbitTriageResult result = service.triageReviews(createRequest(defaultCrConfig(3)));

        assertThat(result.resolvedThreads()).isZero();
        assertThat(result.deferredHumanThreads()).isEqualTo(2);
        assertThat(result.humanInterventionRequired()).isTrue();
        verify(worktreeService).resetToBase(tempDir, "sha-1", "target-agent");
        verify(worktreeService, never()).pushBranch(any(), any());
    }

    @Test
    @DisplayName("Given pending status timing out cleanly and GraphQL error payload - when triageReviews runs - then surfaces RemoteException")
    void givenPendingTimeoutAndGraphQlError_whenTriageRuns_thenThrowsRemoteException() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        GitHubGraphQlClient graphQlClient = mock(GitHubGraphQlClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(factory.createGitHubGraphQlClient("https://api.github.com/graphql")).thenReturn(graphQlClient);

        when(restClient.listCommitStatuses("Bearer tok", "thoweber", "dev-agent", "sha-1", 100))
            .thenReturn(List.of(new GitHubDtos.CommitStatusResponse("pending", "CodeRabbit", "In progress")));
        ObjectNode errResp = mapper.createObjectNode();
        errResp.putArray("errors").addObject().put("message", "Bad credentials");
        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && req.query().contains("reviewThreads"))))
            .thenReturn(errResp);

        AtomicInteger ticks = new AtomicInteger();
        Clock advancingClock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() {
                return Instant.parse("2026-12-03T12:00:00Z").plusSeconds(ticks.getAndIncrement() * 700L);
            }
        };

        CodeRabbitTriageService service = new CodeRabbitTriageService(
            factory, mock(CodeRabbitTriageAiService.class), mock(RemoteRemediationAiService.class),
            mock(AdrContextRetriever.class), mock(VerifiedBranchPublisher.class), new SecretRedactionFilter(),
            new PollingBackoff(advancingClock, d -> {})
        );

        CodeRabbitTriageService.CodeRabbitTriageRequest req = createRequest(defaultCrConfig(2));
        assertThatThrownBy(() -> service.triageReviews(req))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("Bad credentials");
    }

    @Test
    @DisplayName("Given blank rebuttal/dismissal replies, flat path, and null line metadata - when triageReviews runs - then applies fallback text")
    void givenBlankRepliesAndNullLines_whenTriageRuns_thenAppliesFallbackReplies() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        GitHubGraphQlClient graphQlClient = mock(GitHubGraphQlClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(factory.createGitHubGraphQlClient("https://api.github.com/graphql")).thenReturn(graphQlClient);
        when(restClient.listCommitStatuses("Bearer tok", "thoweber", "dev-agent", "sha-1", 100))
            .thenReturn(List.of(new GitHubDtos.CommitStatusResponse("success", "other", "ok")));
        when(restClient.listIssueComments("Bearer tok", "thoweber", "dev-agent", 42L, 100, 1))
            .thenReturn(List.of(GitHubDtos.IssueCommentResponse.builder().id(1L).user(null).body("Review in progress").build()));

        ObjectNode page = mapper.createObjectNode();
        ObjectNode conn = page.putObject("data").putObject("repository").putObject("pullRequest").putObject("reviewThreads");
        conn.putObject("pageInfo").put("hasNextPage", true).put("endCursor", "  ");
        ArrayNode nodes = conn.putArray("nodes");
        ObjectNode t1 = threadNode("PRRT_REBUT_NULL", false, "App.java", List.of(
            commentNode("C1", "coderabbitai[bot]", "Bot", "Rebut null")
        ));
        t1.putNull("line");
        t1.putNull("originalLine");
        nodes.add(t1);
        nodes.add(threadNode("PRRT_DISMISS_NULL", false, "", List.of(
            commentNode("C2", "coderabbitai[bot]", "Bot", "Dismiss null")
        )));

        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && req.query().contains("reviewThreads"))))
            .thenReturn(page);
        ObjectNode mutationOk = mapper.createObjectNode();
        mutationOk.putObject("data");
        when(graphQlClient.execute(eq("Bearer tok"), argThat(req -> nonNull(req) && !req.query().contains("reviewThreads"))))
            .thenReturn(mutationOk);

        CodeRabbitTriageAiService triageAi = mock(CodeRabbitTriageAiService.class);
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Rebut null")), anyString()))
            .thenReturn(ReviewTriageDecision.builder().action(ReviewTriageAction.REBUT_WITH_ADR).citedAdrId("ADR-014").replyBody(" ").build());
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Dismiss null")), anyString()))
            .thenReturn(ReviewTriageDecision.builder().action(ReviewTriageAction.DISMISS).replyBody("").build());

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");
        CodeRabbitTriageService service = new CodeRabbitTriageService(
            factory, triageAi, mock(RemoteRemediationAiService.class), adrRetriever,
            mock(VerifiedBranchPublisher.class), new SecretRedactionFilter(),
            new PollingBackoff(Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC), d -> {})
        );

        CodeRabbitTriageService.CodeRabbitTriageResult result = service.triageReviews(createRequest(defaultCrConfig(2)));

        assertThat(result.resolvedThreads()).isEqualTo(2);
        ArgumentCaptor<GitHubDtos.GraphQlRequest> replyCaptor = ArgumentCaptor.forClass(GitHubDtos.GraphQlRequest.class);
        verify(graphQlClient, times(5)).execute(eq("Bearer tok"), replyCaptor.capture());
        assertThat(replyCaptor.getAllValues())
            .filteredOn(req -> req.query().contains("addPullRequestReviewThreadReply"))
            .extracting(req -> req.variables().get("body").toString())
            .anySatisfy(body -> assertThat(body).contains("[ADR-014]"))
            .anySatisfy(body -> assertThat(body).contains("Dismissed automated finding."));
    }

    @Test
    @DisplayName("Given CodeRabbit initial NOT_DETECTED then COMPLETED and ACCEPT_AND_FIX no-changes - when triageReviews runs - then waits startup grace and defers")
    void givenStartupGraceAndAcceptFixNoChanges_whenTriageRuns_thenHandlesCleanly() {
        CodeRabbitGraphQlGateway gateway = mock(CodeRabbitGraphQlGateway.class);
        when(gateway.inspectPresence(any(), eq("tok"), eq(42L), eq(CommitSha.of("sha-1"))))
            .thenReturn(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.NOT_DETECTED)
            .thenReturn(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.COMPLETED);
        when(gateway.fetchAllReviewThreads(any(), eq("tok"), eq(42L)))
            .thenReturn(List.of(ReviewThreadMother.unresolvedCodeRabbit("T-1", "src/A.java", "Fix")));

        CodeRabbitTriageAiService triageAi = mock(CodeRabbitTriageAiService.class);
        when(triageAi.classify(anyString(), anyString()))
            .thenReturn(ReviewTriageDecision.builder().action(ReviewTriageAction.ACCEPT_AND_FIX).build());

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(true);

        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.commitChanges(eq(tempDir), anyString())).thenReturn(false);

        CodeRabbitTriageService service = new CodeRabbitTriageService(
            gateway,
            triageAi,
            mock(RemoteRemediationAiService.class),
            adrRetriever,
            new VerifiedBranchPublisher(verifier, worktreeService),
            new SecretRedactionFilter(),
            new PollingBackoff(Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC), d -> {})
        );

        CodeRabbitTriageService.CodeRabbitTriageResult result = service.triageReviews(createRequest(defaultCrConfig(2)));

        assertThat(result.resolvedThreads()).isZero();
        assertThat(result.deferredHumanThreads()).isEqualTo(1);
        assertThat(result.humanInterventionRequired()).isTrue();
    }

    @Test
    @DisplayName("Given rebuttal already citing ADR, blank citedAdrId, and blank file path on ACCEPT_AND_FIX - when triaged - then avoids duplicate ADR tag and uses workspace commit fallback")
    void givenAlreadyCitedAdrAndBlankPathFix_whenTriaged_thenFormatsCleanly() {
        CodeRabbitGraphQlGateway gateway = mock(CodeRabbitGraphQlGateway.class);
        when(gateway.inspectPresence(any(), eq("tok"), eq(42L), eq(CommitSha.of("sha-1"))))
            .thenReturn(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.COMPLETED);
        when(gateway.fetchAllReviewThreads(any(), eq("tok"), eq(42L)))
            .thenReturn(List.of(
                ReviewThreadMother.unresolvedCodeRabbit("T-1", "", "Fix root script"),
                ReviewThreadMother.unresolvedCodeRabbit("T-2", "src/B.java", "Use interface"),
                ReviewThreadMother.unresolvedCodeRabbit("T-3", "src/C.java", "Drop rule")
            ));

        CodeRabbitTriageAiService triageAi = mock(CodeRabbitTriageAiService.class);
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Fix root script")), anyString()))
            .thenReturn(ReviewTriageDecision.builder().action(ReviewTriageAction.ACCEPT_AND_FIX).replyBody("").build());
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Use interface")), anyString()))
            .thenReturn(ReviewTriageDecision.builder()
                .action(ReviewTriageAction.REBUT_WITH_ADR)
                .citedAdrId("ADR-002")
                .replyBody("Governed by ADR-002 SPI separation.")
                .build());
        when(triageAi.classify(argThat(s -> nonNull(s) && s.contains("Drop rule")), anyString()))
            .thenReturn(ReviewTriageDecision.builder()
                .action(ReviewTriageAction.REBUT_WITH_ADR)
                .citedAdrId("  ")
                .replyBody("Keep explicit invariant.")
                .build());

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(true);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.commitChanges(tempDir, "fix(review): address review finding in workspace")).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-9");

        CodeRabbitTriageService service = new CodeRabbitTriageService(
            gateway,
            triageAi,
            mock(RemoteRemediationAiService.class),
            adrRetriever,
            new VerifiedBranchPublisher(verifier, worktreeService),
            new SecretRedactionFilter(),
            new PollingBackoff(Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC), d -> {})
        );

        CodeRabbitTriageService.CodeRabbitTriageResult result = service.triageReviews(createRequest(defaultCrConfig(2)));

        assertThat(result.resolvedThreads()).isEqualTo(3);
        assertThat(result.pushedCommit()).isTrue();
        assertThat(result.headSha()).contains(CommitSha.of("sha-9"));
        verify(gateway).replyAndResolveThread(
            any(), eq("tok"), eq("T-1"),
            argThat(body -> body.contains("Applied code fix and verified locally."))
        );
        verify(gateway).replyAndResolveThread(
            any(), eq("tok"), eq("T-2"),
            argThat(body -> body.startsWith("Governed by ADR-002 SPI separation."))
        );
        verify(gateway).replyAndResolveThread(
            any(), eq("tok"), eq("T-3"),
            argThat(body -> body.startsWith("Keep explicit invariant."))
        );
        assertThat(new CodeRabbitTriageService(
            gateway, triageAi, mock(RemoteRemediationAiService.class), adrRetriever,
            new VerifiedBranchPublisher(new GitWorktreeService()), new SecretRedactionFilter(), new RecordingCdiEvent<>()
        )).isNotNull();
    }

    @Test
    @DisplayName("Given CodeRabbit triage AI captures token usage - when classify runs - then emits CostUpdatedEvent with real taskId")
    void givenTriageCapturesUsage_whenTriageRuns_thenEmitsCostWithTaskId() {
        CodeRabbitGraphQlGateway gateway = mock(CodeRabbitGraphQlGateway.class);
        when(gateway.inspectPresence(any(), eq("tok"), eq(42L), eq(CommitSha.of("sha-1"))))
            .thenReturn(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.COMPLETED);
        when(gateway.fetchAllReviewThreads(any(), eq("tok"), eq(42L)))
            .thenReturn(List.of(ReviewThreadMother.unresolvedCodeRabbit("T-99", "src/Foo.java", "Check edge case")));

        CodeRabbitTriageAiService triageAi = mock(CodeRabbitTriageAiService.class);
        when(triageAi.classify(anyString(), anyString())).thenAnswer(_ -> {
            LlmTelemetryRecorder.capture(ChatResponse.builder()
                .aiMessage(AiMessage.from("{}"))
                .modelName("gemini-2.5-flash")
                .tokenUsage(new TokenUsage(200, 50))
                .build());
            return ReviewTriageDecision.builder()
                .action(ReviewTriageAction.DISMISS)
                .replyBody("Invariant verified.")
                .build();
        });
        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");
        RecordingCdiEvent<UiEvent> uiEvents = new RecordingCdiEvent<>();
        CodeRabbitTriageService service = new CodeRabbitTriageService(
            gateway,
            triageAi,
            mock(RemoteRemediationAiService.class),
            adrRetriever,
            new VerifiedBranchPublisher(mock(PrePushChangeVerifier.class), mock(GitWorktreeService.class)),
            new SecretRedactionFilter(),
            uiEvents
        );

        service.triageReviews(createRequest(defaultCrConfig(1)));

        assertThat(uiEvents.events())
            .filteredOn(CostUpdatedEvent.class::isInstance)
            .map(CostUpdatedEvent.class::cast)
            .singleElement()
            .satisfies(cost -> {
                assertThat(cost.taskId()).isEqualTo(TaskId.of("TASK-42"));
                assertThat(cost.cognitivePhase()).isEqualTo(CognitivePhase.REMEDIATION);
                assertThat(cost.promptTokens()).isEqualTo(200);
                assertThat(cost.completionTokens()).isEqualTo(50);
            });
    }

    private DevAgentConfig defaultCrConfig(int maxTurns) {
        return configLoader.loadFromYaml("""
            agent:
              delivery:
                coderabbit:
                  enabled: true
                  max-bot-turns: %d
                  poll-timeout: "10m"
                  poll-interval: "20s"
            """.formatted(maxTurns));
    }

    private ObjectNode buildThreadsGraphQlResponse() {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode prNode = root.putObject("data").putObject("repository").putObject("pullRequest");
        prNode.put("id", "PR_42");
        ObjectNode conn = prNode.putObject("reviewThreads");
        conn.putObject("pageInfo").put("hasNextPage", false).putNull("endCursor");
        ArrayNode nodes = conn.putArray("nodes");

        nodes.add(threadNode("PRRT_FIX", false, "src/App.java", List.of(
            commentNode("C1", "coderabbitai[bot]", "Bot", "Missing null check")
        )));
        nodes.add(threadNode("PRRT_REBUT", false, "src/Path.java", List.of(
            commentNode("C2", "coderabbitai[bot]", "Bot", "Use symlink here")
        )));
        nodes.add(threadNode("PRRT_HUMAN", false, "src/Human.java", List.of(
            commentNode("C3", "coderabbitai[bot]", "Bot", "Rename method"),
            commentNode("C4", "alice-dev", "User", "Please keep this name")
        )));
        // 1 opening + 4 replies >= maxBotTurns(2) * 2
        nodes.add(threadNode("PRRT_PINGPONG", false, "src/Loop.java", List.of(
            commentNode("C5", "coderabbitai[bot]", "Bot", "Initial suggestion"),
            commentNode("C6", "dev-agent[bot]", "Bot", "Reply 1"),
            commentNode("C7", "coderabbitai[bot]", "Bot", "Follow-up 1"),
            commentNode("C6B", "dev-agent[bot]", "Bot", "Reply 2"),
            commentNode("C7B", "coderabbitai[bot]", "Bot", "Follow-up 2")
        )));
        nodes.add(threadNode("PRRT_DISMISS", false, "src/Style.java", List.of(
            commentNode("C8", "coderabbitai[bot]", "Bot", "Nitpick style preference")
        )));
        nodes.add(threadNode("PRRT_DONE", true, "src/Done.java", List.of(
            commentNode("C9", "coderabbitai[bot]", "Bot", "Old comment")
        )));
        return root;
    }

    private ObjectNode threadNode(String id, boolean resolved, String path, List<ObjectNode> comments) {
        ObjectNode thread = mapper.createObjectNode();
        thread.put("id", id);
        thread.put("isResolved", resolved);
        thread.put("isOutdated", false);
        thread.put("path", path);
        thread.put("line", 10);
        thread.put("originalLine", 10);
        ObjectNode commentsConn = thread.putObject("comments");
        commentsConn.putObject("pageInfo").put("hasNextPage", false).putNull("endCursor");
        ArrayNode arr = commentsConn.putArray("nodes");
        comments.forEach(arr::add);
        return thread;
    }

    private ObjectNode commentNode(String id, String login, String typeName, String body) {
        ObjectNode c = mapper.createObjectNode();
        c.put("id", id);
        c.putObject("author").put("login", login).put("__typename", typeName);
        c.put("body", body);
        c.put("createdAt", "2026-12-03T12:00:00Z");
        return c;
    }

    private CodeRabbitTriageService.CodeRabbitTriageRequest createRequest(DevAgentConfig config) {
        CodeRabbitTriageService.CodeRabbitTriageRequest request = CodeRabbitTriageService.CodeRabbitTriageRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .taskId(TaskId.of("TASK-42"))
            .coordinate(GitHubCoordinateMother.githubCom())
            .token("tok")
            .pullRequest(PullRequestRefMother.ready(42L))
            .branch(BranchName.of("feature/TASK-42"))
            .headSha(CommitSha.of("sha-1"))
            .rulesContext("Rules")
            .deliveryConfig(config.delivery())
            .build();
        assertThat(request.targetDir()).isEqualTo(TargetDir.DEFAULT);
        return request;
    }
}
