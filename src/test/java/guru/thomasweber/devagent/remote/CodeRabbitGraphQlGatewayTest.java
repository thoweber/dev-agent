package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.testutil.GitHubCoordinateMother;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static java.util.Objects.nonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CodeRabbitGraphQlGatewayTest {

    @Test
    @DisplayName("Given paginated PR issue comments - when inspectPresence called - then scans later pages for CodeRabbit status")
    void givenPaginatedIssueComments_whenInspectPresence_thenScansAllPages() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCommitStatuses("Bearer tok", "thoweber", "dev-agent", "sha-1", 100))
            .thenReturn(List.of());

        List<GitHubDtos.IssueCommentResponse> page1 = IntStream.rangeClosed(1, 100)
            .mapToObj(i -> GitHubDtos.IssueCommentResponse.builder()
                .id(i)
                .user(new GitHubDtos.UserDto("bot", "Bot"))
                .body("Comment " + i)
                .build())
            .toList();
        List<GitHubDtos.IssueCommentResponse> page2 = List.of(
            GitHubDtos.IssueCommentResponse.builder()
                .id(101L)
                .user(new GitHubDtos.UserDto("coderabbitai[bot]", "Bot"))
                .body("Currently processing new changes in this PR")
                .build()
        );

        when(restClient.listIssueComments("Bearer tok", "thoweber", "dev-agent", 42L, 100, 1)).thenReturn(page1);
        when(restClient.listIssueComments("Bearer tok", "thoweber", "dev-agent", 42L, 100, 2)).thenReturn(page2);

        CodeRabbitGraphQlGateway gateway = new CodeRabbitGraphQlGateway(factory, new SecretRedactionFilter());
        CodeRabbitGraphQlGateway.CodeRabbitPresenceState state = gateway.inspectPresence(
            GitHubCoordinateMother.githubCom(), "tok", 42L, CommitSha.of("sha-1")
        );

        assertThat(state).isEqualTo(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.IN_PROGRESS);
    }

    @Test
    @DisplayName("Given no CodeRabbit status or comments - when inspectPresence called - then returns NOT_DETECTED")
    void givenNoCodeRabbitSignals_whenInspectPresence_thenReturnsNotDetected() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCommitStatuses(anyString(), eq("thoweber"), eq("dev-agent"), eq("sha-1"), eq(100)))
            .thenReturn(null);
        when(restClient.listIssueComments(anyString(), eq("thoweber"), eq("dev-agent"), eq(42L), eq(100), eq(1)))
            .thenReturn(null);

        CodeRabbitGraphQlGateway gateway = new CodeRabbitGraphQlGateway(factory, new SecretRedactionFilter());

        assertThat(gateway.inspectPresence(GitHubCoordinateMother.githubCom(), "tok", 42L, CommitSha.of("sha-1")))
            .isEqualTo(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.NOT_DETECTED);
    }

    @Test
    @DisplayName("Given CodeRabbit issue comment completed or duplicate cursor loop - when gateway inspects - then stops cleanly")
    void givenCompletedIssueCommentAndDuplicateCursors_whenGatewayCalled_thenHandlesCleanly() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        GitHubGraphQlClient graphQlClient = mock(GitHubGraphQlClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(factory.createGitHubGraphQlClient("https://api.github.com/graphql")).thenReturn(graphQlClient);

        when(restClient.listCommitStatuses(anyString(), eq("thoweber"), eq("dev-agent"), eq("sha-1"), eq(100)))
            .thenReturn(List.of());
        when(restClient.listIssueComments(anyString(), eq("thoweber"), eq("dev-agent"), eq(42L), eq(100), eq(1)))
            .thenReturn(List.of(GitHubDtos.IssueCommentResponse.builder()
                .id(1L).user(new GitHubDtos.UserDto("coderabbitai[bot]", "Bot")).body("Summary complete").build()));

        CodeRabbitGraphQlGateway gateway = new CodeRabbitGraphQlGateway(factory, new SecretRedactionFilter());
        assertThat(gateway.inspectPresence(GitHubCoordinateMother.githubCom(), "tok", 42L, CommitSha.of("sha-1")))
            .isEqualTo(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.COMPLETED);

        ObjectMapper mapper = JacksonTestFixture.objectMapper();
        ObjectNode resp1 = mapper.createObjectNode();
        ObjectNode conn1 = resp1.putObject("data").putObject("repository").putObject("pullRequest").putObject("reviewThreads");
        conn1.putObject("pageInfo").put("hasNextPage", true).put("endCursor", "CUR_DUP");
        ObjectNode t1 = conn1.putArray("nodes").addObject();
        t1.put("id", "T1").put("isResolved", false).put("isOutdated", false).put("path", "A.java").putNull("line").putNull("originalLine");
        ObjectNode cConn = t1.putObject("comments");
        cConn.putObject("pageInfo").put("hasNextPage", true).put("endCursor", "NC_DUP");
        ObjectNode c1 = cConn.putArray("nodes").addObject();
        c1.put("id", "C1").put("body", "Hi").putNull("createdAt");
        c1.putObject("author").put("login", "bot").put("__typename", "Bot");

        ObjectNode nestedDup = mapper.createObjectNode();
        ObjectNode nConn = nestedDup.putObject("data").putObject("node").putObject("comments");
        nConn.putObject("pageInfo").put("hasNextPage", true).put("endCursor", "NC_DUP");
        nConn.putArray("nodes");

        when(graphQlClient.execute(anyString(), argThat(r -> nonNull(r) && r.query().contains("reviewThreads"))))
            .thenReturn(resp1);
        when(graphQlClient.execute(anyString(), argThat(r -> nonNull(r) && r.query().contains("node(id:"))))
            .thenReturn(nestedDup);

        assertThat(gateway.fetchAllReviewThreads(GitHubCoordinateMother.githubCom(), "tok", 42L))
            .hasSize(2);

        // Pending commit status, null user in issue comment, non-coderabbit comment, and empty cursor / non-array nodes
        when(restClient.listCommitStatuses(anyString(), eq("thoweber"), eq("dev-agent"), eq("sha-p"), eq(100)))
            .thenReturn(List.of(
                new GitHubDtos.CommitStatusResponse("success", "ci", "ok"),
                new GitHubDtos.CommitStatusResponse("pending", "CodeRabbit", "running")
            ));
        assertThat(gateway.inspectPresence(GitHubCoordinateMother.githubCom(), "tok", 42L, CommitSha.of("sha-p")))
            .isEqualTo(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.IN_PROGRESS);

        when(restClient.listCommitStatuses(anyString(), eq("thoweber"), eq("dev-agent"), eq("sha-c"), eq(100)))
            .thenReturn(List.of());
        when(restClient.listIssueComments(anyString(), eq("thoweber"), eq("dev-agent"), eq(42L), eq(100), eq(1)))
            .thenReturn(List.of(
                GitHubDtos.IssueCommentResponse.builder().id(1L).user(null).body(null).build(),
                GitHubDtos.IssueCommentResponse.builder().id(2L).user(new GitHubDtos.UserDto("coderabbitai[bot]", "Bot")).body("Review in progress").build()
            ));
        assertThat(gateway.inspectPresence(GitHubCoordinateMother.githubCom(), "tok", 42L, CommitSha.of("sha-c")))
            .isEqualTo(CodeRabbitGraphQlGateway.CodeRabbitPresenceState.IN_PROGRESS);
    }

    @Test
    @DisplayName("Given unbounded distinct GraphQL cursors - when fetching review threads - then terminates at MAX_GRAPHQL_PAGES ceiling")
    void givenUnboundedGraphQlCursors_whenFetchingThreads_thenTerminatesAtPageCeiling() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubGraphQlClient graphQlClient = mock(GitHubGraphQlClient.class);
        when(factory.createGitHubGraphQlClient("https://api.github.com/graphql")).thenReturn(graphQlClient);

        ObjectMapper mapper = JacksonTestFixture.objectMapper();
        AtomicInteger pageCounter = new AtomicInteger(0);
        when(graphQlClient.execute(eq("Bearer tok"), any()))
            .thenAnswer(_ -> {
                int page = pageCounter.incrementAndGet();
                ObjectNode root = mapper.createObjectNode();
                ObjectNode conn = root.putObject("data").putObject("repository").putObject("pullRequest").putObject("reviewThreads");
                conn.putArray("nodes");
                ObjectNode pageInfo = conn.putObject("pageInfo");
                pageInfo.put("hasNextPage", true);
                pageInfo.put("endCursor", "cursor-" + page);
                return root;
            });

        CodeRabbitGraphQlGateway gateway = new CodeRabbitGraphQlGateway(factory, new SecretRedactionFilter());
        assertThat(gateway.fetchAllReviewThreads(GitHubCoordinateMother.githubCom(), "tok", 42L)).isEmpty();
        assertThat(pageCounter.get()).isEqualTo(20);
    }
}
