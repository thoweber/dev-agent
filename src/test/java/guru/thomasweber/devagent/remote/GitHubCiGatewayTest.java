package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.model.CiCheckRun;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.testutil.CiCheckRunMother;
import guru.thomasweber.devagent.testutil.GitHubCoordinateMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GitHubCiGatewayTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given paginated GitHub check-runs response - when fetchCheckRuns called - then maps all pages into CiCheckRun domain models")
    void givenPaginatedCheckRuns_whenFetched_thenMapsAllPagesToDomain() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);

        List<GitHubDtos.CheckRunItem> fullPage = IntStream.range(1, 101)
            .mapToObj(i -> GitHubDtos.CheckRunItem.builder()
                .id(i)
                .name(i == 1 ? null : "job-" + i)
                .status("completed")
                .conclusion("success")
                .detailsUrl("https://github.com/runs/" + i)
                .build())
            .toList();
        GitHubDtos.CheckRunItem secondPageItem = GitHubDtos.CheckRunItem.builder()
            .id(101L).name("job-101").status("completed").conclusion("failure").build();

        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(101, fullPage));
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 2))
            .thenReturn(new GitHubDtos.CheckRunsResponse(101, List.of(secondPageItem)));

        GitHubCiGateway gateway = new GitHubCiGateway(factory, mock(GitHubJobLogDownloader.class), new RemoteLogSanitizer());
        List<CiCheckRun> runs = gateway.fetchCheckRuns(GitHubCoordinateMother.githubCom(), "tok", CommitSha.of("sha-1"));

        assertThat(runs).hasSize(101);
        assertThat(runs.getFirst().name()).isEmpty();
        assertThat(runs.getLast().id()).isEqualTo(101L);
        assertThat(runs.getLast().conclusion()).isEqualTo("failure");
    }

    @Test
    @DisplayName("Given failing CiCheckRun - when log download succeeds or throws RemoteException - then enriches domain model cleanly")
    void givenFailingCheckRun_whenEnrichedWithLog_thenRedactsAndHandlesErrors() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubJobLogDownloader logDownloader = mock(GitHubJobLogDownloader.class);
        when(logDownloader.downloadJobLog(any(), eq(10L), eq("tok")))
            .thenReturn("[ERROR] token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234 compile error");
        when(logDownloader.downloadJobLog(any(), eq(20L), eq("tok")))
            .thenThrow(new RemoteException("HTTP 403 token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234"));

        GitHubCiGateway gateway = new GitHubCiGateway(factory, logDownloader, new RemoteLogSanitizer());
        CiCheckRun okEnriched = gateway.fetchFailingCheckRunWithLog(
            GitHubCoordinateMother.githubCom(), "tok", CiCheckRunMother.failed(10L, "build", "failure"), tempDir
        );
        CiCheckRun errEnriched = gateway.fetchFailingCheckRunWithLog(
            GitHubCoordinateMother.githubCom(), "tok", CiCheckRunMother.failed(20L, "test", "failure"), tempDir
        );

        assertThat(okEnriched.logExcerpt()).contains("compile error").doesNotContain("ghp_1234567890");
        assertThat(errEnriched.logExcerpt()).contains("Job log unavailable").doesNotContain("ghp_1234567890");
        GitHubCoordinate missingRunCoord = GitHubCoordinateMother.githubCom();
        assertThatThrownBy(() -> gateway.fetchFailingCheckRunWithLog(missingRunCoord, "tok", null, tempDir))
            .isInstanceOf(NullPointerException.class);

        when(logDownloader.downloadJobLog(any(), eq(30L), eq("tok"))).thenThrow(new RemoteException("  "));
        CiCheckRun blankErrEnriched = gateway.fetchFailingCheckRunWithLog(
            GitHubCoordinateMother.githubCom(), "tok", CiCheckRunMother.failed(30L, "blank", "failure"), tempDir
        );
        assertThat(blankErrEnriched.logExcerpt()).isEqualTo("Job log unavailable: ");
    }

    @Test
    @DisplayName("Given null or empty check-runs page - when fetchCheckRuns called - then stops pagination cleanly")
    void givenNullOrEmptyCheckRuns_whenFetched_thenReturnsEmptyOrStops() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-empty", 100, 1))
            .thenReturn(null)
            .thenReturn(new GitHubDtos.CheckRunsResponse(5, List.of()));

        GitHubCiGateway gateway = new GitHubCiGateway(factory, mock(GitHubJobLogDownloader.class), new RemoteLogSanitizer());

        assertThat(gateway.fetchCheckRuns(GitHubCoordinateMother.githubCom(), "tok", CommitSha.of("sha-empty"))).isEmpty();
        assertThat(gateway.fetchCheckRuns(GitHubCoordinateMother.githubCom(), "tok", CommitSha.of("sha-empty"))).isEmpty();
    }
}
