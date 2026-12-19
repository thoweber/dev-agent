package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.AdrContextRetriever;
import guru.thomasweber.devagent.cognitive.LoopCircuitBreaker;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.testutil.GitHubCoordinateMother;
import guru.thomasweber.devagent.testutil.PullRequestRefMother;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.TargetDir;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SonarCloudRemediationServiceTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given disabled Sonar config - when remediateIfNeeded called - then skips cleanly")
    void givenDisabledSonar_whenRemediate_thenSkips() {
        DevAgentConfig config = configLoader.loadFromYaml("");
        SonarCloudRemediationService service = new SonarCloudRemediationService(
            mock(RemoteClientFactory.class),
            mock(BackendBuildService.class),
            mock(RemoteRemediationAiService.class),
            mock(AdrContextRetriever.class),
            mock(VerifiedBranchPublisher.class),
            new SecretRedactionFilter(),
            d -> {}
        );

        SonarCloudRemediationService.SonarRemediationResult result = service.remediateIfNeeded(
            createRequest(config, PullRequestRefMother.draft(15L))
        );

        assertThat(result.passed()).isTrue();
        assertThat(result.skipped()).isTrue();
        assertThat(result.fixesApplied()).isZero();
    }

    @Test
    @DisplayName("Given missing projectKey in config and BackendBuildService - when remediateIfNeeded runs - then skips cleanly")
    void givenMissingProjectKey_whenRemediate_thenSkips() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.resolveSonarProjectKey(tempDir)).thenReturn(Optional.empty());
        DevAgentConfig noKeyConfig = configLoader.loadFromYaml("""
            agent:
              delivery:
                sonar:
                  enabled: true
            """);
        SonarCloudRemediationService service = new SonarCloudRemediationService(
            mock(RemoteClientFactory.class), buildService, mock(RemoteRemediationAiService.class),
            mock(AdrContextRetriever.class), mock(VerifiedBranchPublisher.class), new SecretRedactionFilter(), d -> {}
        );

        SonarCloudRemediationService.SonarRemediationResult result = service.remediateIfNeeded(
            createRequest(noKeyConfig, PullRequestRefMother.draft(1L))
        );

        assertThat(result.skipped()).isTrue();
        assertThat(result.passed()).isTrue();
    }

    @Test
    @DisplayName("Given pending NONE status then ERROR gate with java:S1144 issue - when remediateIfNeeded runs - then waits, patches, waits for CI, and passes")
    void givenPendingThenErrorGate_whenRemediate_thenPatchesWaitsForCiAndPasses() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.resolveSonarProjectKey(tempDir)).thenReturn(Optional.of("thoweber_dev-agent"));

        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);

        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("thoweber_dev-agent"), eq(15L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("NONE")))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("OK")));

        SonarCloudDtos.SonarIssueItem issue = SonarCloudDtos.SonarIssueItem.builder()
            .key("AY-1")
            .rule("java:S1144")
            .severity("MAJOR")
            .component("thoweber_dev-agent:src/App.java")
            .line(12)
            .message("Remove unused private method")
            .build();
        when(sonarClient.searchPullRequestIssues(any(), eq("thoweber_dev-agent"), eq(15L), eq("false"), eq(100), eq(1)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder()
                .total(1)
                .p(1)
                .ps(100)
                .issues(List.of(issue))
                .build());

        RemoteRemediationAiService aiService = mock(RemoteRemediationAiService.class);
        when(aiService.remediateSonarIssues(anyString(), anyString(), anyString())).thenReturn("Removed dead method");

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.retrieveTopAdrs(any(), anyString(), anyInt())).thenReturn(List.of());
        when(adrRetriever.formatAdrs(any())).thenReturn("No ADRs");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(true);

        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.commitChanges(tempDir, "fix(sonar): resolve java:S1144")).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-2");

        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any())).thenReturn(
            RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-2")).turnsUsed(0).build()
        );
        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        when(breaker.recordFailure(any(TaskId.class), anyString(), eq(tempDir))).thenReturn(LoopAction.CONTINUE);

        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              delivery:
                ci:
                  enabled: true
                sonar:
                  enabled: true
              budget:
                max-self-healing-retries: 3
            """);

        SonarCloudRemediationService service = new SonarCloudRemediationService(
            new SonarCloudGateway(factory),
            buildService,
            aiService,
            adrRetriever,
            new VerifiedBranchPublisher(verifier, worktreeService),
            SonarCloudRemediationService.RemediationGuards.builder()
                .ciHealingService(ciService)
                .circuitBreaker(breaker)
                .secretFilter(new SecretRedactionFilter())
                .sleeper(d -> {})
                .build()
        );

        SonarCloudRemediationService.SonarRemediationResult result = service.remediateIfNeeded(
            createRequest(config, PullRequestRefMother.draft(15L))
        );

        assertThat(result.passed()).isTrue();
        assertThat(result.fixesApplied()).isEqualTo(1);
        assertThat(result.headSha()).contains(CommitSha.of("sha-2"));
        verify(worktreeService).commitChanges(tempDir, "fix(sonar): resolve java:S1144");
        verify(worktreeService).pushBranch(tempDir, "feature/TASK-15");
        verify(ciService, times(1)).pollAndHeal(any());
        verify(breaker).recordSuccess(TaskId.of("TASK-SONAR-15"));
    }

    @Test
    @DisplayName("Given persistent SonarCloud ERROR with empty issues - when remediateIfNeeded runs - then returns failed result")
    void givenPersistentSonarErrorWithoutIssues_whenRemediate_thenReturnsFailed() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("my_key"), eq(15L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")));
        when(sonarClient.searchPullRequestIssues(any(), eq("my_key"), eq(15L), eq("false"), eq(100), eq(1)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(0).p(1).ps(100).issues(List.of()).build());

        SonarCloudRemediationService service = new SonarCloudRemediationService(
            factory, mock(BackendBuildService.class), mock(RemoteRemediationAiService.class),
            mock(AdrContextRetriever.class), mock(VerifiedBranchPublisher.class), new SecretRedactionFilter(), d -> {}
        );

        SonarCloudRemediationService.SonarRemediationResult result = service.remediateIfNeeded(
            createRequest(sonarConfigWithRetries(3), PullRequestRefMother.draft(15L))
        );

        assertThat(result.passed()).isFalse();
        assertThat(result.status()).isEqualTo("ERROR");
    }

    @Test
    @DisplayName("Given rejected local verification on Sonar fix - when remediateIfNeeded retries and succeeds - then resets dirty worktree first")
    void givenRejectedLocalBuild_whenRemediate_thenResetsDirtyWorktreeAndContinues() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("my_key"), eq(2L)))
            .thenReturn(null)
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")));

        SonarCloudDtos.SonarIssueItem i1 = SonarCloudDtos.SonarIssueItem.builder()
            .key("K1").rule("java:S1").severity("MAJOR").component("c").line(1).message("m1").build();
        SonarCloudDtos.SonarIssueItem i2 = SonarCloudDtos.SonarIssueItem.builder()
            .key("K2").rule("java:S2").severity("MINOR").component("c").line(2).message("m2").build();
        SonarCloudDtos.SonarIssueItem i3 = SonarCloudDtos.SonarIssueItem.builder()
            .key("K3").rule("java:S3").severity("MINOR").component("c").line(3).message("m3").build();
        SonarCloudDtos.SonarIssueItem i4 = SonarCloudDtos.SonarIssueItem.builder()
            .key("K4").rule("java:S4").severity("MINOR").component("c").line(4).message("m4").build();

        when(sonarClient.searchPullRequestIssues(any(), eq("my_key"), eq(2L), eq("false"), eq(100), eq(1)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(4).p(1).ps(100).issues(List.of(i1, i2)).build());
        when(sonarClient.searchPullRequestIssues(any(), eq("my_key"), eq(2L), eq("false"), eq(100), eq(2)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(4).p(2).ps(100).issues(List.of(i3, i4)).build());

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(false)
            .thenReturn(true);

        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.commitChanges(tempDir, "fix(sonar): resolve java:S1, java:S2, java:S3"))
            .thenReturn(false);

        SonarCloudRemediationService service = new SonarCloudRemediationService(
            factory, mock(BackendBuildService.class), mock(RemoteRemediationAiService.class),
            adrRetriever, new VerifiedBranchPublisher(verifier, worktreeService), new SecretRedactionFilter(), d -> {}
        );

        SonarCloudRemediationService.SonarRemediationResult result = service.remediateIfNeeded(
            createRequest(sonarConfigWithRetries(2), PullRequestRefMother.draft(2L))
        );

        assertThat(result.passed()).isFalse();
        assertThat(result.summary()).contains("no workspace changes");
        verify(worktreeService).resetToBase(tempDir, "sha-1", "target-agent");
    }

    @Test
    @DisplayName("Given tripped breaker, zero retries, or blank rule fallback - when remediateIfNeeded runs - then enforces invariants")
    void givenTrippedBreakerOrZeroRetriesOrBlankRules_whenRemediate_thenHandlesCleanly() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);

        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("my_key"), eq(3L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")));
        SonarCloudRemediationService zeroService = new SonarCloudRemediationService(
            factory, mock(BackendBuildService.class), mock(RemoteRemediationAiService.class),
            mock(AdrContextRetriever.class), mock(VerifiedBranchPublisher.class), new SecretRedactionFilter(), d -> {}
        );
        assertThat(zeroService.remediateIfNeeded(
            createRequest(sonarConfigWithRetries(0), PullRequestRefMother.draft(3L))
        ).passed()).isFalse();

        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("my_key"), eq(4L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(null))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("OK")));
        when(sonarClient.searchPullRequestIssues(any(), eq("my_key"), eq(4L), eq("false"), eq(100), eq(1)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(1).p(1).ps(100).issues(List.of(
                SonarCloudDtos.SonarIssueItem.builder().key("KB").rule("  ").severity("INFO").component("c").line(null).message("msg").build()
            )).build());

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(true);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.commitChanges(tempDir, "fix(sonar): resolve quality gate issues")).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-4");

        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        when(breaker.recordFailure(any(TaskId.class), anyString(), eq(tempDir)))
            .thenReturn(LoopAction.TRIP_AND_HALT)
            .thenReturn(LoopAction.ROLLBACK_AND_PIVOT);

        SonarCloudRemediationService breakerService = new SonarCloudRemediationService(
            new SonarCloudGateway(factory),
            mock(BackendBuildService.class),
            mock(RemoteRemediationAiService.class),
            adrRetriever,
            new VerifiedBranchPublisher(verifier, worktreeService),
            SonarCloudRemediationService.RemediationGuards.builder()
                .circuitBreaker(breaker)
                .secretFilter(new SecretRedactionFilter())
                .sleeper(d -> {})
                .build()
        );

        SonarCloudRemediationService.SonarRemediationResult tripped = breakerService.remediateIfNeeded(
            createRequest(sonarConfigWithRetries(2), PullRequestRefMother.draft(4L))
        );
        assertThat(tripped.passed()).isFalse();
        assertThat(tripped.summary()).contains("LoopCircuitBreaker");

        SonarCloudRemediationService.SonarRemediationResult passedAfterPivot = breakerService.remediateIfNeeded(
            createRequest(sonarConfigWithRetries(2), PullRequestRefMother.draft(4L))
        );
        assertThat(passedAfterPivot.passed()).isTrue();
    }

    @Test
    @DisplayName("Given local rejection exhausting retries, failing post-push CI, and >25 issues - when remediateIfNeeded runs - then returns FAILED cleanly")
    void givenRejectedExhaustionAndFailingPostPushCi_whenRemediate_thenFailsCleanly() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("my_key"), eq(5L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")));

        List<SonarCloudDtos.SonarIssueItem> manyIssues = IntStream.rangeClosed(1, 28)
            .mapToObj(i -> SonarCloudDtos.SonarIssueItem.builder()
                .key("M-" + i).rule("java:S100" + i).severity("MINOR").component("A.java").line(i).message("msg").build())
            .toList();
        when(sonarClient.searchPullRequestIssues(any(), eq("my_key"), eq(5L), eq("false"), eq(100), eq(1)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(28).p(1).ps(100).issues(manyIssues).build());

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(false)
            .thenReturn(true);

        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.commitChanges(eq(tempDir), anyString())).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-2");

        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any())).thenReturn(
            RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.FAILED).headSha(CommitSha.of("sha-2")).summary("Post-Sonar CI failed").build()
        );

        SonarCloudRemediationService service = new SonarCloudRemediationService(
            new SonarCloudGateway(factory),
            mock(BackendBuildService.class),
            mock(RemoteRemediationAiService.class),
            adrRetriever,
            new VerifiedBranchPublisher(verifier, worktreeService),
            SonarCloudRemediationService.RemediationGuards.builder()
                .ciHealingService(ciService)
                .secretFilter(new SecretRedactionFilter())
                .sleeper(d -> {})
                .build()
        );

        DevAgentConfig ciEnabled = configLoader.loadFromYaml("""
            agent:
              delivery:
                ci:
                  enabled: true
                sonar:
                  enabled: true
                  project-key: "my_key"
              budget:
                max-self-healing-retries: 1
            """);
        SonarCloudRemediationService.SonarRemediationRequest localRejectReq = createRequest(ciEnabled, PullRequestRefMother.draft(5L));

        SonarCloudRemediationService.SonarRemediationResult localReject = service.remediateIfNeeded(localRejectReq);
        assertThat(localReject.passed()).isFalse();
        assertThat(localReject.summary()).contains("rejected SonarCloud fix");

        SonarCloudRemediationService.SonarRemediationResult postCiFail = service.remediateIfNeeded(localRejectReq);
        assertThat(postCiFail.passed()).isFalse();
        assertThat(postCiFail.summary()).isEqualTo("Post-Sonar CI failed");
    }

    @Test
    @DisplayName("Given prolonged NONE status, null buildService, and ci-disabled push retry - when remediateIfNeeded runs - then handles fallbacks and pending cap")
    void givenProlongedNoneStatusAndFallbacks_whenRemediate_thenHandlesCleanly() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        SonarCloudRestClient sonarClient = mock(SonarCloudRestClient.class);
        when(factory.createSonarCloudRestClient("https://sonarcloud.io")).thenReturn(sonarClient);

        // 6 NONE polls exceed MAX_PENDING_POLLS(5) and exhaust safely
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("my_key"), eq(6L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("NONE")));

        SonarCloudRemediationService noBuildService = new SonarCloudRemediationService(
            factory, mock(BackendBuildService.class), mock(RemoteRemediationAiService.class),
            mock(AdrContextRetriever.class), mock(VerifiedBranchPublisher.class), new SecretRedactionFilter(), d -> {}
        );
        DevAgentConfig noKeyConfig = configLoader.loadFromYaml("""
            agent:
              delivery:
                sonar:
                  enabled: true
            """);
        assertThat(noBuildService.remediateIfNeeded(createRequest(noKeyConfig, PullRequestRefMother.draft(6L))).skipped()).isTrue();
        assertThat(noBuildService.remediateIfNeeded(
            createRequest(sonarConfigWithRetries(1), PullRequestRefMother.draft(6L))
        ).passed()).isFalse();

        // Successful push when CI is disabled (uses sleeper path) + null rule in issues
        when(sonarClient.getPullRequestQualityGateStatus(any(), eq("my_key"), eq(7L)))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("ERROR")))
            .thenReturn(new SonarCloudDtos.SonarQualityGateResponse(new SonarCloudDtos.ProjectStatusDto("OK")));
        when(sonarClient.searchPullRequestIssues(any(), eq("my_key"), eq(7L), eq("false"), eq(100), eq(1)))
            .thenReturn(SonarCloudDtos.SonarIssuesSearchResponse.builder().total(1).p(1).ps(100).issues(List.of(
                SonarCloudDtos.SonarIssueItem.builder().key("N1").rule(null).severity("MINOR").component("A.java").line(1).message("m").build()
            )).build());

        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        when(adrRetriever.formatAdrs(any())).thenReturn("ADRs");
        PrePushChangeVerifier verifier = mock(PrePushChangeVerifier.class);
        when(verifier.verifyChanges(any(PrePushChangeVerifier.VerificationRequest.class)))
            .thenReturn(true);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.commitChanges(tempDir, "fix(sonar): resolve quality gate issues")).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-8");

        SonarCloudRemediationService sleeperService = new SonarCloudRemediationService(
            factory, mock(BackendBuildService.class), mock(RemoteRemediationAiService.class),
            adrRetriever, new VerifiedBranchPublisher(verifier, worktreeService), new SecretRedactionFilter(), d -> {}
        );
        SonarCloudRemediationService.SonarRemediationResult sleeperPass = sleeperService.remediateIfNeeded(
            createRequest(sonarConfigWithRetries(2), PullRequestRefMother.draft(7L))
        );
        assertThat(sleeperPass.passed()).isTrue();
        assertThat(sleeperPass.headSha()).contains(CommitSha.of("sha-8"));

        SonarCloudRemediationService defaultConstructorService = new SonarCloudRemediationService(
            new SonarCloudGateway(), mock(BackendBuildService.class), mock(RemoteRemediationAiService.class),
            new AdrContextRetriever(), new VerifiedBranchPublisher(new GitWorktreeService()),
            mock(RemoteCiHealingService.class), mock(LoopCircuitBreaker.class), new SecretRedactionFilter(), new RecordingCdiEvent<>()
        );
        assertThat(defaultConstructorService.remediateIfNeeded(createRequest(noKeyConfig, PullRequestRefMother.draft(8L))).skipped()).isTrue();
    }

    @Test
    @DisplayName("Given null required SonarRemediationRequest fields - when building - then fails fast with NullPointerException")
    void givenNullRequiredSonarRemediationRequestFields_whenBuilding_thenFailsFast() {
        PullRequestRef pr = PullRequestRefMother.draft(11L);
        var coordinate = GitHubCoordinateMother.githubCom();
        TaskId taskId = TaskId.of("TASK-SONAR-11");
        BranchName branch = BranchName.of("feature/TASK-11");

        var missingRepoRoot = SonarCloudRemediationService.SonarRemediationRequest.builder()
            .worktreePath(tempDir)
            .coordinate(coordinate)
            .taskId(taskId)
            .pullRequest(pr)
            .branch(branch);
        assertThatThrownBy(missingRepoRoot::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("repoRoot");

        var missingTaskId = SonarCloudRemediationService.SonarRemediationRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .coordinate(coordinate)
            .pullRequest(pr)
            .branch(branch);
        assertThatThrownBy(missingTaskId::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("taskId");

        var missingBranch = SonarCloudRemediationService.SonarRemediationRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .coordinate(coordinate)
            .taskId(taskId)
            .pullRequest(pr);
        assertThatThrownBy(missingBranch::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("branch");
    }

    private DevAgentConfig sonarConfigWithRetries(int retries) {
        return configLoader.loadFromYaml("""
            agent:
              delivery:
                ci:
                  enabled: false
                sonar:
                  enabled: true
                  project-key: "my_key"
              budget:
                max-self-healing-retries: %d
            """.formatted(retries));
    }

    private SonarCloudRemediationService.SonarRemediationRequest createRequest(DevAgentConfig config, PullRequestRef pr) {
        SonarCloudRemediationService.SonarRemediationRequest request = SonarCloudRemediationService.SonarRemediationRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .coordinate(GitHubCoordinateMother.githubCom())
            .githubToken("ghp_tok")
            .taskId(TaskId.of("TASK-SONAR-15"))
            .pullRequest(pr)
            .branch(BranchName.of("feature/TASK-15"))
            .headSha(CommitSha.of("sha-1"))
            .baseCommit(CommitSha.of("abc123"))
            .rulesContext("Rules")
            .sonarToken("squ_secret")
            .deliveryConfig(config.delivery())
            .budgetConfig(config.budget())
            .build();
        assertThat(request.targetDir()).isEqualTo(TargetDir.DEFAULT);
        return request;
    }
}
