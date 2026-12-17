package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.model.SonarQualityGateResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SonarCloudGatewayTest {

    @Test
    @DisplayName("Given OK or NONE SonarCloud status - when fetchQualityGateAndIssues called - then avoids unnecessary issue search")
    void givenOkOrNoneStatus_whenFetched_thenSkipsIssueSearch() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("proj"), eq(7L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("OK")))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("NONE")))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("  ")));

        SonarCloudGateway gateway = new SonarCloudGateway(factory);

        SonarQualityGateResult ok = gateway.fetchQualityGateAndIssues("https://sonarcloud.io", "squ_tok", "proj", 7L);
        SonarQualityGateResult none = gateway.fetchQualityGateAndIssues("https://sonarcloud.io", "squ_tok", "proj", 7L);
        String blankStatus = gateway.fetchQualityGateStatus("https://sonarcloud.io", "squ_tok", "proj", 7L);

        assertThat(ok.status()).isEqualTo("OK");
        assertThat(ok.issues()).isEmpty();
        assertThat(none.status()).isEqualTo("NONE");
        assertThat(none.issues()).isEmpty();
        assertThat(blankStatus).isEqualTo("ERROR");
        verify(sonarClient, never()).searchPullRequestIssues(any(), any(), any(Long.class), any(), any(Integer.class), any(Integer.class));
        verify(sonarClient, never()).searchPublicPullRequestIssues(any(), any(Long.class), any(), any(Integer.class), any(Integer.class));
    }

    @Test
    @DisplayName("Given ERROR status and multiple pages - when fetchQualityGateAndIssues called - then maps all pages into SonarIssue domain models")
    void givenErrorGateWithIssues_whenFetched_thenMapsToDomain() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("proj"), eq(8L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")));
        when(sonarClient.searchPullRequestIssues(any(), eq("proj"), eq(8L), eq("false"), eq(100), eq(1)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder()
                .total(1)
                .p(1)
                .ps(100)
                .issues(List.of(
                    SonarCloudDtos.SonarIssueItem.builder()
                        .key("I-1").rule("java:S1144").severity("MAJOR").component("App.java").line(10).message("Unused").build()
                ))
                .build());

        SonarCloudGateway gateway = new SonarCloudGateway(factory);
        SonarQualityGateResult res = gateway.fetchQualityGateAndIssues("https://sonarcloud.io", "squ_tok", "proj", 8L);

        assertThat(res.status()).isEqualTo("ERROR");
        assertThat(res.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.key()).isEqualTo("I-1");
            assertThat(issue.rule()).isEqualTo("java:S1144");
        });
    }

    @Test
    @DisplayName("Given multi-page or null SonarCloud issues response - when fetchQualityGateAndIssues called - then handles pagination boundaries")
    void givenMultiPageAndNullSearchResponses_whenFetched_thenHandlesCleanly() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("proj"), eq(9L)))
            .thenReturn(null)
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")));

        List<SonarCloudDtos.SonarIssueItem> page1 = IntStream.rangeClosed(1, 100)
            .mapToObj(i -> SonarCloudDtos.SonarIssueItem.builder()
                .key("I-" + i).rule("java:S1144").severity("MAJOR").component("App.java").line(i).message("msg").build())
            .toList();
        when(sonarClient.searchPullRequestIssues(any(), eq("proj"), eq(9L), eq("false"), eq(100), eq(1)))
            .thenReturn(null)
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(101).p(1).ps(100).issues(page1).build());
        when(sonarClient.searchPullRequestIssues(any(), eq("proj"), eq(9L), eq("false"), eq(100), eq(2)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(101).p(2).ps(100).issues(List.of()).build());

        SonarCloudGateway gateway = new SonarCloudGateway(factory);

        SonarQualityGateResult nullGateAndNullIssues = gateway.fetchQualityGateAndIssues("https://sonarcloud.io", "squ_tok", "proj", 9L);
        assertThat(nullGateAndNullIssues.status()).isEqualTo("ERROR");
        assertThat(nullGateAndNullIssues.issues()).isEmpty();

        SonarQualityGateResult fullThenEmpty = gateway.fetchQualityGateAndIssues("https://sonarcloud.io", "squ_tok", "proj", 9L);
        assertThat(fullThenEmpty.issues()).hasSize(100);

        // Two full pages matching total(101) cleanly terminates via total count
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("proj"), eq(10L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto(null)));
        when(sonarClient.searchPullRequestIssues(any(), eq("proj"), eq(10L), eq("false"), eq(100), eq(1)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(101).p(1).ps(100).issues(page1).build());
        when(sonarClient.searchPullRequestIssues(any(), eq("proj"), eq(10L), eq("false"), eq(100), eq(2)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(101).p(2).ps(100).issues(List.of(page1.getFirst())).build());

        SonarQualityGateResult nullStatusTwoPages = gateway.fetchQualityGateAndIssues("https://sonarcloud.io", "squ_tok", "proj", 10L);
        assertThat(nullStatusTwoPages.status()).isEqualTo("ERROR");
        assertThat(nullStatusTwoPages.issues()).hasSize(101);

        // Public SonarCloud path (blank token omits Authorization header cleanly via dedicated REST endpoints)
        when(sonarClient.getPublicPullRequestQualityGateStatus("proj", 11L))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")));
        when(sonarClient.searchPublicPullRequestIssues("proj", 11L, "false", 100, 1))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder()
                .total(1)
                .p(1)
                .ps(100)
                .issues(List.of(
                    SonarCloudDtos.SonarIssueItem.builder()
                        .key("PUB-1").rule("java:S1192").severity("CRITICAL").component("B.java").line(null).message("dup").build()
                ))
                .build());
        SonarQualityGateResult publicResult = gateway.fetchQualityGateAndIssues("https://sonarcloud.io", "", "proj", 11L);
        assertThat(publicResult.status()).isEqualTo("ERROR");
        assertThat(publicResult.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.key()).isEqualTo("PUB-1");
            assertThat(issue.line()).isZero();
        });
    }
}
