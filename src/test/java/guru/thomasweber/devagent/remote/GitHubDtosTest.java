package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GitHubDtosTest {

    @Test
    @DisplayName("Given GitHub DTO builders - when built and copied - then expose expected fields and defensive collections")
    void givenDtoBuilders_whenBuilt_thenExposeFields() {
        GitHubDtos.CreatePullRequestRequest createReq = GitHubDtos.CreatePullRequestRequest.builder()
            .title("feat: add metrics")
            .body("Automated PR")
            .head("feature/TASK-1")
            .base("main")
            .draft(true)
            .build();
        assertThat(createReq.draft()).isTrue();
        assertThat(createReq.toBuilder().draft(false).build().draft()).isFalse();

        GitHubDtos.PullRequestResponse prResp = GitHubDtos.PullRequestResponse.builder()
            .number(15L)
            .nodeId("PR_kwDO15")
            .htmlUrl("https://github.com/thoweber/dev-agent/pull/15")
            .draft(true)
            .head(new GitHubDtos.PullRequestHeadDto("feature/TASK-1", "abc123"))
            .build();
        assertThat(prResp.head().sha()).isEqualTo("abc123");
        assertThat(prResp.toBuilder().number(16L).build().number()).isEqualTo(16L);

        GitHubDtos.CheckRunItem item = GitHubDtos.CheckRunItem.builder()
            .id(99L)
            .name("build")
            .status("completed")
            .conclusion("success")
            .detailsUrl("https://github.com/runs/99")
            .build();
        GitHubDtos.CheckRunsResponse runsResp = new GitHubDtos.CheckRunsResponse(1, List.of(item));
        assertThat(runsResp.checkRuns()).containsExactly(item);
        assertThat(new GitHubDtos.CheckRunsResponse(0, null).checkRuns()).isEmpty();
        assertThat(item.toBuilder().conclusion("failure").build().conclusion()).isEqualTo("failure");

        GitHubDtos.IssueCommentResponse commentResp = GitHubDtos.IssueCommentResponse.builder()
            .id(5L)
            .user(new GitHubDtos.UserDto("coderabbitai[bot]", "Bot"))
            .body("Review completed")
            .updatedAt("2026-12-03T12:00:00Z")
            .build();
        assertThat(commentResp.user().login()).isEqualTo("coderabbitai[bot]");
        assertThat(commentResp.toBuilder().body("Edited").build().body()).isEqualTo("Edited");

        GitHubDtos.GraphQlRequest gql = new GitHubDtos.GraphQlRequest("query {}", Map.of("pr", 15));
        assertThat(gql.variables()).containsEntry("pr", 15);
        assertThat(new GitHubDtos.GraphQlRequest("query {}", null).variables()).isEmpty();
        assertThat(new GitHubDtos.AddLabelsRequest(null).labels()).isEmpty();
    }
}
