package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.cognitive.AdrContextRetriever;
import guru.thomasweber.devagent.cognitive.AdrDiscoveryService;
import guru.thomasweber.devagent.cognitive.ArchitectGatekeeper;
import guru.thomasweber.devagent.cognitive.Bm25Retriever;
import guru.thomasweber.devagent.cognitive.LoopCircuitBreaker;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.LoopAction;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.testutil.GateVerdictMother;
import guru.thomasweber.devagent.testutil.GitHubCoordinateMother;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RemoteCiHealingServiceTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given disabled CI config - when pollAndHeal called - then returns PASSED immediately")
    void givenDisabledCi_whenPollAndHeal_thenReturnsPassedImmediately() {
        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              delivery:
                ci:
                  enabled: false
            """);
        RemoteCiHealingService service = createService(
            mock(RemoteClientFactory.class), mock(RemoteRemediationAiService.class),
            mock(BackendBuildService.class), mock(ArchitectGatekeeper.class), mock(LoopCircuitBreaker.class),
            mock(GitWorktreeService.class), Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        RemoteCiHealingService.CiHealingResult result = service.pollAndHeal(createRequest(config));

        assertThat(result.status()).isEqualTo(CiCheckStatus.PASSED);
        assertThat(result.turnsUsed()).isZero();
    }

    @Test
    @DisplayName("Given invalid CI job-filter-regex - when pollAndHeal called - then throws IllegalArgumentException")
    void givenInvalidRegex_whenPollAndHeal_thenThrowsIllegalArgument() {
        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              delivery:
                ci:
                  enabled: true
                  job-filter-regex: "[unclosed"
            """);
        RemoteCiHealingService service = createService(
            mock(RemoteClientFactory.class), mock(RemoteRemediationAiService.class),
            mock(BackendBuildService.class), mock(ArchitectGatekeeper.class), mock(LoopCircuitBreaker.class),
            mock(GitWorktreeService.class), Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        RemoteCiHealingService.CiHealingRequest invalidReq = createRequest(config);
        assertThatThrownBy(() -> service.pollAndHeal(invalidReq))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("job-filter-regex");

        assertThat(new RemoteCiHealingService(
            new GitHubCiGateway(), mock(RemoteRemediationAiService.class),
            new AdrContextRetriever(), new VerifiedBranchPublisher(new GitWorktreeService()),
            mock(LoopCircuitBreaker.class), new RecordingCdiEvent<>()
        )).isNotNull();
    }

    @Test
    @DisplayName("Given failing CI check-run then passing after AI patch - when pollAndHeal runs - then downloads log, patches, verifies locally, pushes, and passes")
    void givenFailingCiThenFix_whenPollAndHeal_thenHealsAndPasses() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);

        GitHubDtos.CheckRunItem pendingRun = GitHubDtos.CheckRunItem.builder()
            .id(10L).name("build-maven").status("in_progress").conclusion(null).build();
        GitHubDtos.CheckRunItem ignoredRun = GitHubDtos.CheckRunItem.builder()
            .id(11L).name("docs-preview").status("completed").conclusion("failure").build();
        GitHubDtos.CheckRunItem failedRun = GitHubDtos.CheckRunItem.builder()
            .id(10L).name("build-maven").status("completed").conclusion("failure").build();
        GitHubDtos.CheckRunItem passedRun = GitHubDtos.CheckRunItem.builder()
            .id(12L).name("build-maven").status("completed").conclusion("success").build();

        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(2, List.of(pendingRun, ignoredRun)))
            .thenReturn(new GitHubDtos.CheckRunsResponse(2, List.of(failedRun, ignoredRun)));
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-2", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(passedRun)));
        GitHubJobLogDownloader logDownloader = mock(GitHubJobLogDownloader.class);
        when(logDownloader.downloadJobLog(any(), eq(10L), eq("tok")))
            .thenReturn("[ERROR] /work/App.java:[5,1] cannot find symbol");

        RemoteRemediationAiService aiService = mock(RemoteRemediationAiService.class);
        when(aiService.remediateCiFailure(anyString(), anyString(), anyString())).thenReturn("Fixed symbol");

        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(true);
        when(buildService.compile(tempDir, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(tempDir, "", "*Test", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());

        ArchitectGatekeeper gatekeeper = mock(ArchitectGatekeeper.class);
        when(gatekeeper.evaluate(anyString(), anyString())).thenReturn(GateVerdictMother.approved("Clean"));

        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        when(breaker.recordFailure(eq(TaskId.of("TASK-CI-1")), anyString(), eq(tempDir))).thenReturn(LoopAction.CONTINUE);

        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.computeDiffAgainstBase(tempDir, "sha-1")).thenReturn("--- a/App.java\n+++ b/App.java\n+fix");
        when(worktreeService.commitChanges(eq(tempDir), anyString())).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-2");

        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              delivery:
                ci:
                  enabled: true
                  timeout: "5m"
                  poll-interval: "1s"
                  job-filter-regex: "^build.*"
              budget:
                max-self-healing-retries: 3
            """);

        RemoteCiHealingService service = createService(
            factory, logDownloader, aiService, buildService, gatekeeper, breaker, worktreeService,
            Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        RemoteCiHealingService.CiHealingResult result = service.pollAndHeal(createRequest(config));

        assertThat(result.status()).isEqualTo(CiCheckStatus.PASSED);
        assertThat(result.turnsUsed()).isEqualTo(1);
        assertThat(result.headSha()).contains(CommitSha.of("sha-2"));
        verify(worktreeService).pushBranch(tempDir, "feature/TASK-CI-1");
        verify(aiService).remediateCiFailure(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Given tripped circuit breaker - when pollAndHeal runs - then halts cleanly without invoking AI or pushing")
    void givenTrippedBreaker_whenPollAndHeal_thenHaltsCleanly() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(20L).name("build").status("completed").conclusion("cancelled").build()
            )));
        GitHubJobLogDownloader logDownloader = mock(GitHubJobLogDownloader.class);
        when(logDownloader.downloadJobLog(any(), eq(20L), eq("tok"))).thenThrow(new RemoteException("no logs"));

        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        when(breaker.recordFailure(eq(TaskId.of("TASK-CI-1")), anyString(), eq(tempDir))).thenReturn(LoopAction.TRIP_AND_HALT);
        RemoteRemediationAiService aiService = mock(RemoteRemediationAiService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);

        RemoteCiHealingService service = createService(
            factory, logDownloader, aiService, mock(BackendBuildService.class),
            mock(ArchitectGatekeeper.class), breaker, worktreeService,
            Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        RemoteCiHealingService.CiHealingResult tripped = service.pollAndHeal(createRequest(defaultCiConfig(3)));

        assertThat(tripped.status()).isEqualTo(CiCheckStatus.FAILED);
        assertThat(tripped.summary()).contains("LoopCircuitBreaker");
        verify(worktreeService, never()).pushBranch(any(), any());
    }

    @Test
    @DisplayName("Given empty check-runs until deadline - when pollAndHeal runs - then times out cleanly")
    void givenTimeout_whenPollAndHeal_thenReturnsTimedOut() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(0, List.of()));

        AtomicInteger ticks = new AtomicInteger();
        Clock advancingClock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() {
                return Instant.parse("2026-12-03T12:00:00Z").plusSeconds(ticks.getAndIncrement() * 30L);
            }
        };

        RemoteCiHealingService service = createService(
            factory, mock(RemoteRemediationAiService.class), mock(BackendBuildService.class),
            mock(ArchitectGatekeeper.class), mock(LoopCircuitBreaker.class), mock(GitWorktreeService.class), advancingClock
        );

        RemoteCiHealingService.CiHealingResult timedOut = service.pollAndHeal(createRequest(defaultCiConfig(1)));
        assertThat(timedOut.status()).isEqualTo(CiCheckStatus.TIMED_OUT);
    }

    @Test
    @DisplayName("Given ROLLBACK_AND_PIVOT or INJECT_WARNING - when pollAndHeal invokes AI - then prepends warning to failure context")
    void givenBreakerWarnings_whenPollAndHeal_thenPrependsWarningToPrompt() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(30L).name("build").status("completed").conclusion("failure").build()
            )));
        GitHubJobLogDownloader logDownloader = mock(GitHubJobLogDownloader.class);
        when(logDownloader.downloadJobLog(any(), eq(30L), eq("tok"))).thenReturn("Compilation error");

        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        when(breaker.recordFailure(eq(TaskId.of("TASK-CI-1")), anyString(), eq(tempDir)))
            .thenReturn(LoopAction.INJECT_WARNING)
            .thenReturn(LoopAction.ROLLBACK_AND_PIVOT);

        RemoteRemediationAiService aiService = mock(RemoteRemediationAiService.class);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.computeDiffAgainstBase(any(), anyString())).thenReturn("");
        when(worktreeService.commitChanges(eq(tempDir), anyString())).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-2", "sha-3");
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-2", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(31L).name("build").status("completed").conclusion("failure").build()
            )));
        when(logDownloader.downloadJobLog(any(), eq(31L), eq("tok"))).thenReturn("Compilation error 2");
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-3", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(32L).name("build").status("completed").conclusion("success").build()
            )));

        RemoteCiHealingService service = createService(
            factory, logDownloader, aiService, mock(BackendBuildService.class),
            mock(ArchitectGatekeeper.class), breaker, worktreeService,
            Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        RemoteCiHealingService.CiHealingResult result = service.pollAndHeal(createRequest(defaultCiConfig(3)));

        assertThat(result.status()).isEqualTo(CiCheckStatus.PASSED);
        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(aiService, times(2)).remediateCiFailure(promptCaptor.capture(), anyString(), anyString());
        assertThat(promptCaptor.getAllValues().get(0)).contains("REPEATED FAILURE WARNING");
        assertThat(promptCaptor.getAllValues().get(1)).contains("CIRCUIT BREAKER PIVOT WARNING");
    }

    @Test
    @DisplayName("Given local verification failure on attempt - when pollAndHeal runs - then resets dirty worktree before failing or retrying")
    void givenRejectedLocalBuild_whenPollAndHeal_thenRollsBackDirtyWorktree() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(33L).name("build").status("completed").conclusion(null).build()
            )));
        GitHubJobLogDownloader logDownloader = mock(GitHubJobLogDownloader.class);
        when(logDownloader.downloadJobLog(any(), eq(33L), eq("tok"))).thenReturn("Null conclusion run");

        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        when(breaker.recordFailure(eq(TaskId.of("TASK-CI-1")), anyString(), eq(tempDir))).thenReturn(LoopAction.CONTINUE);

        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(true);
        when(buildService.compile(tempDir, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(1).build());

        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        RemoteCiHealingService service = createService(
            factory, logDownloader, mock(RemoteRemediationAiService.class), buildService,
            mock(ArchitectGatekeeper.class), breaker, worktreeService,
            Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        RemoteCiHealingService.CiHealingResult rejected = service.pollAndHeal(createRequest(defaultCiConfig(1)));

        assertThat(rejected.status()).isEqualTo(CiCheckStatus.FAILED);
        assertThat(rejected.summary()).contains("rejected CI fix");
        verify(worktreeService).resetToBase(tempDir, "sha-1", "target-agent");
    }

    @Test
    @DisplayName("Given zero retries or no workspace changes - when pollAndHeal runs - then fails cleanly without pushing")
    void givenZeroRetriesOrNoChanges_whenPollAndHeal_thenFailsCleanly() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(34L).name("build").status("completed").conclusion("failure").build()
            )));
        GitHubJobLogDownloader logDownloader = mock(GitHubJobLogDownloader.class);
        when(logDownloader.downloadJobLog(any(), eq(34L), eq("tok"))).thenReturn("Build error");

        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        when(breaker.recordFailure(eq(TaskId.of("TASK-CI-1")), anyString(), eq(tempDir))).thenReturn(LoopAction.CONTINUE);
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.computeDiffAgainstBase(any(), anyString())).thenReturn("");
        when(worktreeService.commitChanges(eq(tempDir), anyString())).thenReturn(false);

        RemoteCiHealingService service = createService(
            factory, logDownloader, mock(RemoteRemediationAiService.class), mock(BackendBuildService.class),
            mock(ArchitectGatekeeper.class), breaker, worktreeService,
            Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        RemoteCiHealingService.CiHealingResult zeroBudget = service.pollAndHeal(createRequest(defaultCiConfig(0)));
        assertThat(zeroBudget.status()).isEqualTo(CiCheckStatus.FAILED);
        assertThat(zeroBudget.summary()).contains("exhausted");

        RemoteCiHealingService.CiHealingResult noCommit = service.pollAndHeal(createRequest(defaultCiConfig(1)));
        assertThat(noCommit.status()).isEqualTo(CiCheckStatus.FAILED);
        assertThat(noCommit.summary()).contains("no workspace changes");
    }

    @Test
    @DisplayName("Given neutral check-run conclusion - when pollAndHeal runs - then passes immediately")
    void givenNeutralCheckRun_whenPollAndHeal_thenPasses() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(50L).name("build").status("completed").conclusion("neutral").build()
            )));

        RemoteCiHealingService service = createService(
            factory, mock(RemoteRemediationAiService.class), mock(BackendBuildService.class),
            mock(ArchitectGatekeeper.class), mock(LoopCircuitBreaker.class), mock(GitWorktreeService.class),
            Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        assertThat(service.pollAndHeal(createRequest(defaultCiConfig(1))).status()).isEqualTo(CiCheckStatus.PASSED);
    }

    @Test
    @DisplayName("Given local rejection on attempt 1 with retry budget remaining and unknown conclusion - when pollAndHeal retries - then continues and heals on attempt 2")
    void givenRejectionWithRemainingBudgetAndCustomConclusion_whenRetried_thenHealsOnAttempt2() {
        RemoteClientFactory factory = mock(RemoteClientFactory.class);
        GitHubRestClient restClient = mock(GitHubRestClient.class);
        when(factory.createGitHubRestClient("https://api.github.com")).thenReturn(restClient);
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-1", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(60L).name("build").status("completed").conclusion("stale").build()
            )));
        when(restClient.listCheckRuns("Bearer tok", "thoweber", "dev-agent", "sha-2", 100, 1))
            .thenReturn(new GitHubDtos.CheckRunsResponse(1, List.of(
                GitHubDtos.CheckRunItem.builder().id(61L).name("build").status("completed").conclusion("skipped").build()
            )));
        GitHubJobLogDownloader logDownloader = mock(GitHubJobLogDownloader.class);
        when(logDownloader.downloadJobLog(any(), eq(60L), eq("tok"))).thenReturn("Stale error");

        LoopCircuitBreaker breaker = mock(LoopCircuitBreaker.class);
        when(breaker.recordFailure(eq(TaskId.of("TASK-CI-1")), anyString(), eq(tempDir))).thenReturn(LoopAction.CONTINUE);

        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.hasApplicableBuildSystem(tempDir)).thenReturn(true);
        when(buildService.compile(tempDir, "", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(1).errorCount(1).build())
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());
        when(buildService.test(tempDir, "", "*Test", TargetDir.DEFAULT))
            .thenReturn(SanitizedLog.builder().exitCode(0).errorCount(0).build());

        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.computeDiffAgainstBase(any(), anyString())).thenReturn("");
        when(worktreeService.commitChanges(eq(tempDir), anyString())).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-2");

        RemoteCiHealingService service = createService(
            factory, logDownloader, mock(RemoteRemediationAiService.class), buildService,
            mock(ArchitectGatekeeper.class), breaker, worktreeService,
            Clock.fixed(Instant.parse("2026-12-03T12:00:00Z"), ZoneOffset.UTC)
        );

        RemoteCiHealingService.CiHealingResult result = service.pollAndHeal(createRequest(defaultCiConfig(2)));

        assertThat(result.status()).isEqualTo(CiCheckStatus.PASSED);
        assertThat(result.turnsUsed()).isEqualTo(2);
        verify(worktreeService).resetToBase(tempDir, "sha-1", "target-agent");
    }

    private DevAgentConfig defaultCiConfig(int retries) {
        return configLoader.loadFromYaml("""
            agent:
              delivery:
                ci:
                  enabled: true
                  timeout: "10s"
                  poll-interval: "1s"
              budget:
                max-self-healing-retries: %d
            """.formatted(retries));
    }

    private RemoteCiHealingService createService(
        RemoteClientFactory factory,
        RemoteRemediationAiService aiService,
        BackendBuildService buildService,
        ArchitectGatekeeper gatekeeper,
        LoopCircuitBreaker breaker,
        GitWorktreeService worktreeService,
        Clock clock
    ) {
        return createService(
            factory, mock(GitHubJobLogDownloader.class), aiService,
            buildService, gatekeeper, breaker, worktreeService, clock
        );
    }

    private RemoteCiHealingService createService(
        RemoteClientFactory factory,
        GitHubJobLogDownloader logDownloader,
        RemoteRemediationAiService aiService,
        BackendBuildService buildService,
        ArchitectGatekeeper gatekeeper,
        LoopCircuitBreaker breaker,
        GitWorktreeService worktreeService,
        Clock clock
    ) {
        AdrDiscoveryService adrDiscovery = mock(AdrDiscoveryService.class);
        when(adrDiscovery.discoverRecords(any())).thenReturn(List.of());
        Bm25Retriever bm25 = mock(Bm25Retriever.class);
        when(bm25.search(anyString(), anyInt())).thenReturn(List.of());
        RemoteLogSanitizer sanitizer = new RemoteLogSanitizer(
            new BackendBuildService(new WorkspaceContextResolver(), new SubprocessExecutor()),
            new SecretRedactionFilter()
        );
        return new RemoteCiHealingService(
            new GitHubCiGateway(factory, logDownloader, sanitizer),
            aiService,
            new AdrContextRetriever(adrDiscovery, bm25),
            new VerifiedBranchPublisher(
                new PrePushChangeVerifier(buildService, gatekeeper, worktreeService, new SecretRedactionFilter()),
                worktreeService
            ),
            breaker,
            clock,
            d -> {}
        );
    }

    @Test
    @DisplayName("Given null required CiHealingRequest fields - when building - then fails fast with NullPointerException")
    void givenNullRequiredCiHealingRequestFields_whenBuilding_thenFailsFast() {
        var coordinate = GitHubCoordinateMother.githubCom();
        TaskId taskId = TaskId.of("TASK-CI-1");
        BranchName branch = BranchName.of("feature/TASK-CI-1");
        CommitSha headSha = CommitSha.of("sha-1");

        var missingRepoRoot = RemoteCiHealingService.CiHealingRequest.builder()
            .worktreePath(tempDir)
            .coordinate(coordinate)
            .taskId(taskId)
            .branch(branch)
            .headSha(headSha);
        assertThatThrownBy(missingRepoRoot::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("repoRoot");

        var missingTaskId = RemoteCiHealingService.CiHealingRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .coordinate(coordinate)
            .branch(branch)
            .headSha(headSha);
        assertThatThrownBy(missingTaskId::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("taskId");

        var missingBranch = RemoteCiHealingService.CiHealingRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .coordinate(coordinate)
            .taskId(taskId)
            .headSha(headSha);
        assertThatThrownBy(missingBranch::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("branch");

        var missingHeadSha = RemoteCiHealingService.CiHealingRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .coordinate(coordinate)
            .taskId(taskId)
            .branch(branch);
        assertThatThrownBy(missingHeadSha::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("headSha");
    }

    private RemoteCiHealingService.CiHealingRequest createRequest(DevAgentConfig config) {
        RemoteCiHealingService.CiHealingRequest request = RemoteCiHealingService.CiHealingRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .coordinate(GitHubCoordinateMother.githubCom())
            .token("tok")
            .taskId(TaskId.of("TASK-CI-1"))
            .branch(BranchName.of("feature/TASK-CI-1"))
            .headSha(CommitSha.of("sha-1"))
            .baseCommit(CommitSha.of("abc123"))
            .rulesContext("Follow ADRs.")
            .deliveryConfig(config.delivery())
            .budgetConfig(config.budget())
            .build();
        assertThat(request.targetDir()).isEqualTo(TargetDir.DEFAULT);
        assertThat(request.baseCommit()).contains(CommitSha.of("abc123"));
        return request;
    }
}
