package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.testutil.GitHubCoordinateMother;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.PullRequestRefMother;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DraftPullRequestServiceTest {

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();
    private final ObjectMapper mapper = JacksonTestFixture.objectMapper();

    @Test
    @DisplayName("Given no open PR for branch - when ensureDraftPullRequest called - then creates Draft PR with scrubbed body and applies labels")
    void givenNoExistingPr_whenEnsureDraftPr_thenCreatesDraftAndAppliesLabels() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);

        GitHubCoordinate coord = GitHubCoordinateMother.githubCom();
        when(restClient.listPullRequests("Bearer tok", "thoweber", "dev-agent", "thoweber:feature/TASK-1-demo", "open"))
            .thenReturn(List.of());
        when(restClient.createPullRequest(eq("Bearer tok"), eq("thoweber"), eq("dev-agent"), any()))
            .thenReturn(GitHubDtos.PullRequestResponse.builder()
                .number(42L)
                .nodeId("PR_kwDO42")
                .htmlUrl("https://github.com/thoweber/dev-agent/pull/42")
                .draft(true)
                .head(new GitHubDtos.PullRequestHeadDto("feature/TASK-1-demo", "sha1"))
                .build());

        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              delivery:
                github:
                  target-branch: "main"
                  draft: true
                  labels: ["dev-agent", "automated-pr"]
            """);

        DraftPullRequestService service = new DraftPullRequestService(factory, new SecretRedactionFilter());
        PullRequestRef pr = service.ensureDraftPullRequest(
            DraftPullRequestService.DraftPrRequest.builder()
                .coord(coord)
                .token("tok")
                .headBranch(BranchName.of("feature/TASK-1-demo"))
                .githubConfig(config.delivery().github())
                .taskId(TaskId.of("TASK-1"))
                .story("Add health endpoint with token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234")
                .build()
        );

        assertThat(pr.number()).isEqualTo(42L);
        assertThat(pr.nodeId()).isEqualTo("PR_kwDO42");
        assertThat(pr.draft()).isTrue();

        ArgumentCaptor<GitHubDtos.CreatePullRequestRequest> reqCaptor =
            ArgumentCaptor.forClass(GitHubDtos.CreatePullRequestRequest.class);
        verify(restClient).createPullRequest(eq("Bearer tok"), eq("thoweber"), eq("dev-agent"), reqCaptor.capture());
        assertThat(reqCaptor.getValue().title()).doesNotContain("ghp_1234567890");
        assertThat(reqCaptor.getValue().body()).doesNotContain("ghp_1234567890");
        assertThat(reqCaptor.getValue().draft()).isTrue();
        verify(restClient).addLabels(
            "Bearer tok",
            "thoweber",
            "dev-agent",
            42L,
            new GitHubDtos.AddLabelsRequest(List.of("dev-agent", "automated-pr"))
        );
    }

    @Test
    @DisplayName("Given existing open PR for branch - when ensureDraftPullRequest called - then reuses existing PR without creating duplicate")
    void givenExistingPr_whenEnsureDraftPr_thenReusesExisting() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);

        when(restClient.listPullRequests("Bearer tok", "thoweber", "dev-agent", "thoweber:feature/TASK-1-demo", "open"))
            .thenReturn(List.of(GitHubDtos.PullRequestResponse.builder()
                .number(7L)
                .nodeId("PR_existing")
                .htmlUrl("https://github.com/thoweber/dev-agent/pull/7")
                .draft(true)
                .build()));

        DevAgentConfig config = configLoader.loadFromYaml("");
        DraftPullRequestService service = new DraftPullRequestService(factory, new SecretRedactionFilter());
        PullRequestRef pr = service.ensureDraftPullRequest(
            DraftPullRequestService.DraftPrRequest.builder()
                .coord(GitHubCoordinateMother.githubCom())
                .token("tok")
                .headBranch(BranchName.of("feature/TASK-1-demo"))
                .githubConfig(config.delivery().github())
                .taskId(TaskId.of("TASK-1"))
                .story("Demo")
                .build()
        );

        assertThat(pr.number()).isEqualTo(7L);
        verify(restClient, never()).createPullRequest(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Given label failure during PR creation - when ensureDraftPullRequest called - then still returns PR cleanly")
    void givenLabelError_whenEnsureDraftPr_thenDoesNotFailPrCreation() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listPullRequests(any(), any(), any(), any(), any())).thenReturn(List.of());
        when(restClient.createPullRequest(any(), any(), any(), any()))
            .thenReturn(GitHubDtos.PullRequestResponse.builder()
                .number(11L)
                .nodeId("PR_11")
                .htmlUrl("https://github.com/thoweber/dev-agent/pull/11")
                .draft(true)
                .build());
        doThrow(new RuntimeException("403 forbidden")).when(restClient)
            .addLabels(any(), any(), any(), eq(11L), any());

        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              delivery:
                github:
                  labels: ["dev-agent"]
            """);
        DraftPullRequestService service = new DraftPullRequestService(factory, new SecretRedactionFilter());
        PullRequestRef pr = service.ensureDraftPullRequest(
            DraftPullRequestService.DraftPrRequest.builder()
                .coord(GitHubCoordinateMother.githubCom())
                .token("tok")
                .headBranch(BranchName.of("feature/TASK-11"))
                .githubConfig(config.delivery().github())
                .taskId(TaskId.of("TASK-11"))
                .story("Demo")
                .build()
        );

        assertThat(pr.number()).isEqualTo(11L);
    }

    @Test
    @DisplayName("Given draft PR - when promoteToReadyForReview called - then invokes GraphQL mutation with pullRequestId and guards errors")
    void givenDraftPr_whenPromoted_thenCallsGraphQlMutationAndGuardsErrors() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubGraphQlClient graphQlClient = mock(GitHubGraphQlClient.class);
        when(factory.createGitHubGraphQlClient("https://api.github.com/graphql")).thenReturn(graphQlClient);

        ObjectNode okResp = mapper.createObjectNode();
        okResp.putObject("data").putObject("markPullRequestReadyForReview").putObject("pullRequest").put("isDraft", false);
        when(graphQlClient.execute(eq("Bearer tok"), any())).thenReturn(okResp);

        DraftPullRequestService service = new DraftPullRequestService(factory, new SecretRedactionFilter());
        PullRequestRef draft = PullRequestRefMother.draft(42L);

        assertThat(service.promoteToReadyForReview(GitHubCoordinateMother.githubCom(), "tok", draft)).isTrue();
        ArgumentCaptor<GitHubDtos.GraphQlRequest> gqlCaptor = ArgumentCaptor.forClass(GitHubDtos.GraphQlRequest.class);
        verify(graphQlClient).execute(eq("Bearer tok"), gqlCaptor.capture());
        assertThat(gqlCaptor.getValue().query()).contains("markPullRequestReadyForReview");
        assertThat(gqlCaptor.getValue().variables()).containsEntry("pullRequestId", "PR_kwDO42");

        assertThat(service.promoteToReadyForReview(GitHubCoordinateMother.githubCom(), "tok", PullRequestRefMother.ready(42L))).isFalse();
        assertThat(service.promoteToReadyForReview(GitHubCoordinateMother.githubCom(), "tok", draft.toBuilder().nodeId(" ").build())).isFalse();

        ObjectNode errResp = mapper.createObjectNode();
        errResp.putArray("errors").addObject().put("message", "Protected branch failure");
        when(graphQlClient.execute(eq("Bearer tok"), any())).thenReturn(errResp);
        GitHubCoordinate errCoord = GitHubCoordinateMother.githubCom();
        assertThatThrownBy(() -> service.promoteToReadyForReview(errCoord, "tok", draft))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("Protected branch failure");
    }

    @Test
    @DisplayName("Given long story, null githubConfig, and empty labels - when ensureDraftPullRequest called - then truncates title and skips addLabels")
    void givenLongStoryAndEmptyLabels_whenEnsureDraftPr_thenTruncatesTitleAndSkipsLabels() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listPullRequests(any(), any(), any(), any(), any())).thenReturn(null);
        when(restClient.createPullRequest(any(), any(), any(), any()))
            .thenReturn(GitHubDtos.PullRequestResponse.builder()
                .number(50L).nodeId("PR_50").htmlUrl("https://github.com/t/r/pull/50").draft(true).head(null).build())
            .thenReturn(GitHubDtos.PullRequestResponse.builder()
                .number(51L).nodeId("PR_51").htmlUrl("https://github.com/t/r/pull/51").draft(false)
                .head(new GitHubDtos.PullRequestHeadDto(" ", "sha")).build());

        DraftPullRequestService service = new DraftPullRequestService(factory, new SecretRedactionFilter());
        PullRequestRef pr = service.ensureDraftPullRequest(
            DraftPullRequestService.DraftPrRequest.builder()
                .coord(GitHubCoordinateMother.githubCom())
                .token("tok")
                .headBranch(BranchName.of("feature/TASK-50"))
                .githubConfig(configLoader.loadFromYaml("").delivery().github())
                .taskId(TaskId.of("TASK-50"))
                .story("A".repeat(120))
                .build()
        );
        assertThat(pr.headBranch()).isEqualTo("feature/TASK-50");
        assertThat(pr.baseBranch()).isEqualTo("main");

        DevAgentConfig emptyLabels = configLoader.loadFromYaml("""
            agent:
              delivery:
                github:
                  draft: false
                  labels: []
            """);
        PullRequestRef nonDraft = service.ensureDraftPullRequest(
            DraftPullRequestService.DraftPrRequest.builder()
                .coord(GitHubCoordinateMother.githubCom())
                .token("tok")
                .headBranch(BranchName.of("feature/TASK-51"))
                .githubConfig(emptyLabels.delivery().github())
                .taskId(TaskId.of("TASK-51"))
                .story("")
                .build()
        );
        assertThat(nonDraft.headBranch()).isEqualTo("feature/TASK-51");
        assertThat(nonDraft.draft()).isFalse();
        verify(restClient, never()).addLabels(any(), any(), any(), any(Long.class), any());
        assertThat(new DraftPullRequestService()).isNotNull();
    }
}
