package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.CiCheckStatus;
import guru.thomasweber.devagent.model.CommitSha;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.testutil.GitHubCoordinateMother;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.PullRequestRefMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.workspace.WorkspaceRulesLoader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;

import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RemoteDeliveryOrchestratorTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given offline request - when deliver called - then skips cleanly")
    void givenOffline_whenDeliver_thenSkips() {
        RemoteDeliveryOrchestrator orchestrator = createOrchestrator(
            mock(GitWorktreeService.class), mock(GitHubRemoteResolver.class),
            mock(DraftPullRequestService.class), mock(RemoteCiHealingService.class),
            mock(SonarCloudRemediationService.class), mock(CodeRabbitTriageService.class)
        );

        RemoteDeliveryOutcome offline = orchestrator.deliver(createRequest(true, ""));
        assertThat(offline.skipped()).isTrue();
        assertThat(offline.deliverySucceeded()).isTrue();
        assertThat(offline.skipReason()).contains("Offline");
    }

    @Test
    @DisplayName("Given missing repo, origin, GitHub host, or token - when deliver called - then skips cleanly")
    void givenMissingGitPreconditions_whenDeliver_thenSkipsCleanly() {
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        GitHubRemoteResolver remoteResolver = mock(GitHubRemoteResolver.class);
        RemoteCredentialsResolver credentialsResolver = mock(RemoteCredentialsResolver.class);
        RemoteDeliveryOrchestrator orchestrator = createOrchestrator(
            worktreeService, remoteResolver, credentialsResolver,
            mock(DraftPullRequestService.class), mock(RemoteCiHealingService.class),
            mock(SonarCloudRemediationService.class), mock(CodeRabbitTriageService.class)
        );

        when(worktreeService.isGitRepository(tempDir)).thenReturn(false);
        assertThat(orchestrator.deliver(createRequest(false, "")).skipped()).isTrue();

        when(worktreeService.isGitRepository(tempDir)).thenReturn(true);
        when(worktreeService.hasRemote(tempDir, "origin")).thenReturn(false);
        assertThat(orchestrator.deliver(createRequest(false, "")).skipReason()).contains("origin");

        when(worktreeService.hasRemote(tempDir, "origin")).thenReturn(true);
        when(remoteResolver.resolve(eq(tempDir), any())).thenReturn(Optional.empty());
        assertThat(orchestrator.deliver(createRequest(false, "")).skipped()).isTrue();

        when(remoteResolver.resolve(eq(tempDir), any())).thenReturn(Optional.of(GitHubCoordinateMother.githubCom()));
        when(credentialsResolver.resolveGitHubToken()).thenReturn(Optional.empty());
        assertThat(orchestrator.deliver(createRequest(false, "")).skipReason()).contains("GITHUB_TOKEN");
    }

    @Test
    @DisplayName("Given green CI, Sonar, and clean CodeRabbit triage - when deliver runs - then promotes PR Ready for Review last without merging")
    void givenCleanDelivery_whenDeliverRuns_thenPromotesReadyLast() {
        GitWorktreeService worktreeService = mockGitPreconditions();
        GitHubRemoteResolver remoteResolver = mockResolverPreconditions();
        DraftPullRequestService prService = mock(DraftPullRequestService.class);
        PullRequestRef draftPr = PullRequestRefMother.draft(88L);
        when(prService.ensureDraftPullRequest(any())).thenReturn(draftPr);
        when(prService.promoteToReadyForReview(any(), eq("ghp_tok"), eq(draftPr))).thenReturn(true);

        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any()))
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder()
                .status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).turnsUsed(1).summary("CI passed").build())
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder()
                .status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-2")).turnsUsed(0).summary("Re-verified").build());

        SonarCloudRemediationService sonarService = mock(SonarCloudRemediationService.class);
        when(sonarService.remediateIfNeeded(any())).thenReturn(
            SonarCloudRemediationService.SonarRemediationResult.builder()
                .passed(true).skipped(false).fixesApplied(1).headSha(CommitSha.of("sha-2")).status("OK").summary("Sonar OK").build()
        );

        CodeRabbitTriageService crService = mock(CodeRabbitTriageService.class);
        when(crService.triageReviews(any())).thenReturn(
            CodeRabbitTriageService.CodeRabbitTriageResult.builder()
                .resolvedThreads(2).deferredHumanThreads(0).pushedCommit(false).humanInterventionRequired(false)
                .headSha(CommitSha.of("sha-2")).summary("Triaged").build()
        );

        RemoteDeliveryOrchestrator orchestrator = createOrchestrator(
            worktreeService, remoteResolver, prService, ciService, sonarService, crService
        );

        RemoteDeliveryOutcome outcome = orchestrator.deliver(createRequest(false, ""));

        assertThat(outcome.executed()).isTrue();
        assertThat(outcome.deliverySucceeded()).isTrue();
        assertThat(outcome.promotedReady()).isTrue();
        assertThat(outcome.humanInterventionRequired()).isFalse();
        assertThat(outcome.ciRemediationTurns()).isEqualTo(1);
        assertThat(outcome.sonarFixesApplied()).isEqualTo(1);
        assertThat(outcome.resolvedThreads()).isEqualTo(2);
        assertThat(outcome.initialPrSha()).contains(CommitSha.of("sha-1"));
        assertThat(outcome.finalCommitSha()).contains(CommitSha.of("sha-2"));
        assertThat(outcome.remoteRemediationTurns()).isEqualTo(2);
        assertThat(outcome.triggerSources()).containsExactlyInAnyOrder("REMOTE_CI", "SONAR", "CODERABBIT");
        assertThat(outcome.summaryMessage()).contains("awaiting human review and merge");

        InOrder order = inOrder(prService, ciService, sonarService, crService);
        order.verify(prService).ensureDraftPullRequest(any());
        order.verify(ciService).pollAndHeal(any());
        order.verify(sonarService).remediateIfNeeded(any());
        order.verify(ciService).pollAndHeal(any());
        order.verify(crService).triageReviews(any());
        order.verify(prService).promoteToReadyForReview(any(), eq("ghp_tok"), eq(draftPr));
    }

    @Test
    @DisplayName("Given CodeRabbit human intervention required - when deliver runs - then keeps PR in Draft and marks deliverySucceeded")
    void givenHumanInterventionRequired_whenDeliverRuns_thenKeepsPrInDraft() {
        GitWorktreeService worktreeService = mockGitPreconditions();
        GitHubRemoteResolver remoteResolver = mockResolverPreconditions();
        DraftPullRequestService prService = mock(DraftPullRequestService.class);
        PullRequestRef draftPr = PullRequestRefMother.draft(89L);
        when(prService.ensureDraftPullRequest(any())).thenReturn(draftPr);

        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any())).thenReturn(
            RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).build()
        );
        SonarCloudRemediationService sonarService = mock(SonarCloudRemediationService.class);
        when(sonarService.remediateIfNeeded(any())).thenReturn(
            SonarCloudRemediationService.SonarRemediationResult.builder().passed(true).build()
        );
        CodeRabbitTriageService crService = mock(CodeRabbitTriageService.class);
        when(crService.triageReviews(any())).thenReturn(
            CodeRabbitTriageService.CodeRabbitTriageResult.builder()
                .resolvedThreads(1).deferredHumanThreads(1).humanInterventionRequired(true).headSha(CommitSha.of("sha-1")).build()
        );

        RemoteDeliveryOrchestrator orchestrator = createOrchestrator(
            worktreeService, remoteResolver, prService, ciService, sonarService, crService
        );

        RemoteDeliveryOutcome outcome = orchestrator.deliver(createRequest(false, ""));

        assertThat(outcome.executed()).isTrue();
        assertThat(outcome.deliverySucceeded()).isTrue();
        assertThat(outcome.promotedReady()).isFalse();
        assertThat(outcome.humanInterventionRequired()).isTrue();
        assertThat(outcome.initialPrSha()).contains(CommitSha.of("sha-1"));
        assertThat(outcome.finalCommitSha()).contains(CommitSha.of("sha-1"));
        assertThat(outcome.triggerSources()).containsExactlyInAnyOrder("CODERABBIT", "HUMAN_OVERRIDE");
        assertThat(outcome.summaryMessage()).contains("held in Draft awaiting human intervention");
        verify(prService, never()).promoteToReadyForReview(any(), any(), any());
    }

    @Test
    @DisplayName("Given non-draft PR configuration (draft=false) - when deliver succeeds - then marks deliverySucceeded even when already Ready")
    void givenNonDraftPr_whenDeliverSucceeds_thenMarksDeliverySucceeded() {
        GitWorktreeService worktreeService = mockGitPreconditions();
        GitHubRemoteResolver remoteResolver = mockResolverPreconditions();
        DraftPullRequestService prService = mock(DraftPullRequestService.class);
        PullRequestRef readyPr = PullRequestRefMother.ready(90L);
        when(prService.ensureDraftPullRequest(any())).thenReturn(readyPr);
        when(prService.promoteToReadyForReview(any(), any(), eq(readyPr))).thenReturn(false);

        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any())).thenReturn(
            RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).build()
        );
        SonarCloudRemediationService sonarService = mock(SonarCloudRemediationService.class);
        when(sonarService.remediateIfNeeded(any())).thenReturn(
            SonarCloudRemediationService.SonarRemediationResult.builder().passed(true).headSha(CommitSha.of("sha-1")).build()
        );
        CodeRabbitTriageService crService = mock(CodeRabbitTriageService.class);
        when(crService.triageReviews(any())).thenReturn(
            CodeRabbitTriageService.CodeRabbitTriageResult.builder()
                .resolvedThreads(0).deferredHumanThreads(0).humanInterventionRequired(false).headSha(CommitSha.of("sha-1")).build()
        );

        RemoteDeliveryOrchestrator orchestrator = createOrchestrator(
            worktreeService, remoteResolver, prService, ciService, sonarService, crService
        );

        RemoteDeliveryOutcome outcome = orchestrator.deliver(createRequest(false, "agent:\n  delivery:\n    github:\n      draft: false\n"));

        assertThat(outcome.deliverySucceeded()).isTrue();
        assertThat(outcome.promotedReady()).isFalse();
    }

    @Test
    @DisplayName("Given failing initial CI - when deliver runs - then fails delivery before Sonar or CodeRabbit")
    void givenFailingCi_whenDeliver_thenFailsBeforeSonarAndReview() {
        GitWorktreeService worktreeService = mockGitPreconditions();
        GitHubRemoteResolver remoteResolver = mockResolverPreconditions();
        DraftPullRequestService prService = mock(DraftPullRequestService.class);
        when(prService.ensureDraftPullRequest(any()))
            .thenReturn(PullRequestRefMother.draft(91L));
        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any())).thenReturn(
            RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.FAILED).headSha(CommitSha.of("sha-1")).turnsUsed(3).summary("CI failed").build()
        );
        SonarCloudRemediationService sonarService = mock(SonarCloudRemediationService.class);
        CodeRabbitTriageService crService = mock(CodeRabbitTriageService.class);

        RemoteDeliveryOutcome outcome = createOrchestrator(
            worktreeService, remoteResolver, prService, ciService, sonarService, crService
        ).deliver(createRequest(false, ""));

        assertThat(outcome.deliverySucceeded()).isFalse();
        assertThat(outcome.promotedReady()).isFalse();
        assertThat(outcome.initialPrSha()).contains(CommitSha.of("sha-1"));
        assertThat(outcome.finalCommitSha()).contains(CommitSha.of("sha-1"));
        assertThat(outcome.remoteRemediationTurns()).isEqualTo(3);
        assertThat(outcome.triggerSources()).containsExactly("REMOTE_CI");
        assertThat(outcome.summaryMessage()).contains("CI failed");
        verifyNoInteractions(sonarService, crService);
    }

    @Test
    @DisplayName("Given failing Sonar or failing post-Sonar CI - when deliver runs - then fails cleanly before CodeRabbit")
    void givenFailingSonarOrPostSonarCi_whenDeliver_thenFailsCleanly() {
        GitWorktreeService worktreeService = mockGitPreconditions();
        GitHubRemoteResolver remoteResolver = mockResolverPreconditions();
        DraftPullRequestService prService = mock(DraftPullRequestService.class);
        when(prService.ensureDraftPullRequest(any()))
            .thenReturn(PullRequestRefMother.draft(92L));

        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any())).thenReturn(
            RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).build()
        );
        SonarCloudRemediationService sonarService = mock(SonarCloudRemediationService.class);
        when(sonarService.remediateIfNeeded(any())).thenReturn(
            SonarCloudRemediationService.SonarRemediationResult.builder().passed(false).fixesApplied(1).summary("Sonar ERROR").build()
        );
        CodeRabbitTriageService crService = mock(CodeRabbitTriageService.class);

        RemoteDeliveryOrchestrator orchestrator = createOrchestrator(
            worktreeService, remoteResolver, prService, ciService, sonarService, crService
        );
        RemoteDeliveryOutcome sonarFailed = orchestrator.deliver(createRequest(false, ""));
        assertThat(sonarFailed.deliverySucceeded()).isFalse();
        assertThat(sonarFailed.summaryMessage()).isEqualTo("Sonar ERROR");

        when(ciService.pollAndHeal(any()))
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).build())
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.FAILED).headSha(CommitSha.of("sha-2")).turnsUsed(1).summary("Post-Sonar CI failed").build());
        when(sonarService.remediateIfNeeded(any())).thenReturn(
            SonarCloudRemediationService.SonarRemediationResult.builder().passed(true).fixesApplied(1).headSha(CommitSha.of("sha-2")).build()
        );
        RemoteDeliveryOutcome postSonarFailed = orchestrator.deliver(createRequest(false, ""));
        assertThat(postSonarFailed.deliverySucceeded()).isFalse();
        assertThat(postSonarFailed.summaryMessage()).isEqualTo("Post-Sonar CI failed");
        verifyNoInteractions(crService);
    }

    @Test
    @DisplayName("Given CodeRabbit fix commit with Sonar enabled - when post-review CI and Sonar run - then re-verifies both before Ready promotion")
    void givenCodeRabbitCommitWithSonarEnabled_whenDelivered_thenReverifiesPostReviewCiAndSonar() {
        GitWorktreeService worktreeService = mockGitPreconditions();
        GitHubRemoteResolver remoteResolver = mockResolverPreconditions();
        DraftPullRequestService prService = mock(DraftPullRequestService.class);
        PullRequestRef draftPr = PullRequestRefMother.draft(93L);
        when(prService.ensureDraftPullRequest(any())).thenReturn(draftPr);
        when(prService.promoteToReadyForReview(any(), any(), eq(draftPr))).thenReturn(true);

        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any()))
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).build())
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-3")).turnsUsed(1).build());

        SonarCloudRemediationService sonarService = mock(SonarCloudRemediationService.class);
        when(sonarService.remediateIfNeeded(any()))
            .thenReturn(SonarCloudRemediationService.SonarRemediationResult.builder().passed(true).fixesApplied(0).headSha(CommitSha.of("sha-1")).build())
            .thenReturn(SonarCloudRemediationService.SonarRemediationResult.builder().passed(false).fixesApplied(1).summary("Post-CR Sonar failed").build())
            .thenReturn(SonarCloudRemediationService.SonarRemediationResult.builder().passed(true).fixesApplied(0).headSha(CommitSha.of("sha-1")).build())
            .thenReturn(SonarCloudRemediationService.SonarRemediationResult.builder().passed(true).fixesApplied(1).headSha(CommitSha.of("sha-3")).build());

        CodeRabbitTriageService crService = mock(CodeRabbitTriageService.class);
        when(crService.triageReviews(any())).thenReturn(
            CodeRabbitTriageService.CodeRabbitTriageResult.builder()
                .resolvedThreads(1).deferredHumanThreads(0).pushedCommit(true).headSha(CommitSha.of("sha-3")).build()
        );

        String sonarEnabledYaml = "agent:\n  delivery:\n    sonar:\n      enabled: true\n";
        RemoteDeliveryOrchestrator orchestrator = createOrchestrator(
            worktreeService, remoteResolver, prService, ciService, sonarService, crService
        );

        RemoteDeliveryOutcome postCrSonarFail = orchestrator.deliver(createRequest(false, sonarEnabledYaml));
        assertThat(postCrSonarFail.deliverySucceeded()).isFalse();
        assertThat(postCrSonarFail.promotedReady()).isFalse();
        assertThat(postCrSonarFail.summaryMessage()).isEqualTo("Post-CR Sonar failed");

        when(ciService.pollAndHeal(any()))
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).build())
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-3")).build());
        RemoteDeliveryOutcome fullPass = orchestrator.deliver(createRequest(false, sonarEnabledYaml));
        assertThat(fullPass.deliverySucceeded()).isTrue();
        assertThat(fullPass.promotedReady()).isTrue();
        assertThat(fullPass.initialPrSha()).contains(CommitSha.of("sha-1"));
        assertThat(fullPass.finalCommitSha()).contains(CommitSha.of("sha-3"));
        assertThat(fullPass.remoteRemediationTurns()).isEqualTo(2);
        assertThat(fullPass.triggerSources()).containsExactlyInAnyOrder("SONAR", "CODERABBIT");
    }

    @Test
    @DisplayName("Given null request config - when deliver runs - then loads workspace config via DevAgentConfigLoader")
    void givenNullRequestConfig_whenDeliverRuns_thenLoadsWorkspaceConfig() {
        GitWorktreeService worktreeService = mockGitPreconditions();
        GitHubRemoteResolver remoteResolver = mockResolverPreconditions();
        DraftPullRequestService prService = mock(DraftPullRequestService.class);
        PullRequestRef draftPr = PullRequestRefMother.draft(95L);
        when(prService.ensureDraftPullRequest(any())).thenReturn(draftPr);
        when(prService.promoteToReadyForReview(any(), any(), eq(draftPr))).thenReturn(true);
        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any())).thenReturn(
            RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).build()
        );
        SonarCloudRemediationService sonarService = mock(SonarCloudRemediationService.class);
        when(sonarService.remediateIfNeeded(any())).thenReturn(
            SonarCloudRemediationService.SonarRemediationResult.builder().passed(true).headSha(CommitSha.of("sha-1")).build()
        );
        CodeRabbitTriageService crService = mock(CodeRabbitTriageService.class);
        when(crService.triageReviews(any())).thenReturn(
            CodeRabbitTriageService.CodeRabbitTriageResult.builder().headSha(CommitSha.of("sha-1")).build()
        );

        RemoteDeliveryOrchestrator orchestrator = createOrchestrator(
            worktreeService, remoteResolver, prService, ciService, sonarService, crService
        );
        RemoteDeliveryOrchestrator.DeliveryRequest requestWithNullConfig = createRequest(false, "")
            .toBuilder()
            .config(null)
            .build();

        RemoteDeliveryOutcome outcome = orchestrator.deliver(requestWithNullConfig);

        assertThat(outcome.deliverySucceeded()).isTrue();
        assertThat(outcome.initialPrSha()).contains(CommitSha.of("sha-1"));
        assertThat(outcome.finalCommitSha()).contains(CommitSha.of("sha-1"));
    }

    @Test
    @DisplayName("Given post-CodeRabbit CI failure or failing persistence - when deliver runs - then handles persistence fallback and fails delivery")
    void givenPostReviewCiFailureAndPersistenceError_whenDeliver_thenHandlesCleanly() {
        GitWorktreeService worktreeService = mockGitPreconditions();
        GitHubRemoteResolver remoteResolver = mockResolverPreconditions();
        DraftPullRequestService prService = mock(DraftPullRequestService.class);
        when(prService.ensureDraftPullRequest(any()))
            .thenReturn(PullRequestRefMother.draft(94L));
        RemoteCiHealingService ciService = mock(RemoteCiHealingService.class);
        when(ciService.pollAndHeal(any()))
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.PASSED).headSha(CommitSha.of("sha-1")).build())
            .thenReturn(RemoteCiHealingService.CiHealingResult.builder().status(CiCheckStatus.FAILED).headSha(CommitSha.of("sha-3")).summary("Post-CR CI failed").build());
        SonarCloudRemediationService sonarService = mock(SonarCloudRemediationService.class);
        when(sonarService.remediateIfNeeded(any())).thenReturn(
            SonarCloudRemediationService.SonarRemediationResult.builder().passed(true).headSha(CommitSha.of("sha-1")).build()
        );
        CodeRabbitTriageService crService = mock(CodeRabbitTriageService.class);
        when(crService.triageReviews(any())).thenReturn(
            CodeRabbitTriageService.CodeRabbitTriageResult.builder().resolvedThreads(1).pushedCommit(true).headSha(CommitSha.of("sha-3")).build()
        );

        TaskPersistenceService failingPersistence = mock(TaskPersistenceService.class);
        when(failingPersistence.recordStateChange(any(), any())).thenThrow(new IllegalStateException("db down"));
        WorkspaceRulesLoader rulesLoader = mock(WorkspaceRulesLoader.class);
        when(rulesLoader.loadRulesContext(tempDir)).thenReturn("Rules");

        RemoteDeliveryOrchestrator orchestrator = new RemoteDeliveryOrchestrator(
            worktreeService, remoteResolver, mockCredentialsPreconditions(), prService, ciService, sonarService, crService,
            rulesLoader, new RemotePhaseTracker(JacksonTestFixture.stateSocketService(), failingPersistence, new SecretRedactionFilter()), configLoader
        );

        RemoteDeliveryOutcome outcome = orchestrator.deliver(createRequest(false, ""));

        assertThat(outcome.deliverySucceeded()).isFalse();
        assertThat(outcome.promotedReady()).isFalse();
        assertThat(outcome.summaryMessage()).isEqualTo("Post-CR CI failed");
    }

    @Test
    @DisplayName("Given null required DeliveryRequest fields - when building - then fails fast with NullPointerException")
    void givenNullRequiredDeliveryRequestFields_whenBuilding_thenFailsFast() {
        WorktreeState state = WorktreeStateMother.builder("TASK-88")
            .branch(BranchName.of("feature/TASK-88"))
            .worktreePath(tempDir)
            .build();
        var missingRepoRoot = RemoteDeliveryOrchestrator.DeliveryRequest.builder()
            .worktreePath(tempDir)
            .state(state);
        assertThatThrownBy(missingRepoRoot::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("repoRoot");

        var missingWorktreePath = RemoteDeliveryOrchestrator.DeliveryRequest.builder()
            .repoRoot(tempDir)
            .state(state);
        assertThatThrownBy(missingWorktreePath::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("worktreePath");

        var missingState = RemoteDeliveryOrchestrator.DeliveryRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir);
        assertThatThrownBy(missingState::build)
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("state");
    }

    private GitWorktreeService mockGitPreconditions() {
        GitWorktreeService worktreeService = mock(GitWorktreeService.class);
        when(worktreeService.isGitRepository(tempDir)).thenReturn(true);
        when(worktreeService.hasRemote(tempDir, "origin")).thenReturn(true);
        when(worktreeService.resolveCurrentCommit(tempDir)).thenReturn("sha-1");
        return worktreeService;
    }

    private GitHubRemoteResolver mockResolverPreconditions() {
        GitHubRemoteResolver remoteResolver = mock(GitHubRemoteResolver.class);
        when(remoteResolver.resolve(eq(tempDir), any())).thenReturn(Optional.of(GitHubCoordinateMother.githubCom()));
        return remoteResolver;
    }

    private static RemoteCredentialsResolver mockCredentialsPreconditions() {
        RemoteCredentialsResolver credentialsResolver = mock(RemoteCredentialsResolver.class);
        when(credentialsResolver.resolveGitHubToken()).thenReturn(Optional.of("ghp_tok"));
        when(credentialsResolver.resolveSonarToken()).thenReturn(Optional.of("squ_tok"));
        return credentialsResolver;
    }

    private RemoteDeliveryOrchestrator createOrchestrator(
        GitWorktreeService worktreeService,
        GitHubRemoteResolver remoteResolver,
        DraftPullRequestService prService,
        RemoteCiHealingService ciService,
        SonarCloudRemediationService sonarService,
        CodeRabbitTriageService crService
    ) {
        return createOrchestrator(
            worktreeService,
            remoteResolver,
            mockCredentialsPreconditions(),
            prService,
            ciService,
            sonarService,
            crService
        );
    }

    private RemoteDeliveryOrchestrator createOrchestrator(
        GitWorktreeService worktreeService,
        GitHubRemoteResolver remoteResolver,
        RemoteCredentialsResolver credentialsResolver,
        DraftPullRequestService prService,
        RemoteCiHealingService ciService,
        SonarCloudRemediationService sonarService,
        CodeRabbitTriageService crService
    ) {
        WorkspaceRulesLoader rulesLoader = mock(WorkspaceRulesLoader.class);
        when(rulesLoader.loadRulesContext(tempDir)).thenReturn("Follow ADRs.");
        return new RemoteDeliveryOrchestrator(
            worktreeService,
            remoteResolver,
            credentialsResolver,
            prService,
            ciService,
            sonarService,
            crService,
            rulesLoader,
            new RemotePhaseTracker(JacksonTestFixture.stateSocketService(), mock(TaskPersistenceService.class), new SecretRedactionFilter()),
            configLoader
        );
    }

    private RemoteDeliveryOrchestrator.DeliveryRequest createRequest(boolean offline, String yaml) {
        DevAgentConfig config = configLoader.loadFromYaml(yaml);
        WorktreeState state = WorktreeStateMother.builder("TASK-88")
            .branch(BranchName.of("feature/TASK-88"))
            .worktreePath(tempDir)
            .build();
        RemoteDeliveryOrchestrator.DeliveryRequest request = RemoteDeliveryOrchestrator.DeliveryRequest.builder()
            .repoRoot(tempDir)
            .worktreePath(tempDir)
            .state(state)
            .instruction("Add health check")
            .baseCommit(CommitSha.of("abc123"))
            .offline(offline)
            .config(config)
            .build();
        assertThat(request.targetDir()).isEqualTo(TargetDir.DEFAULT);
        return request;
    }
}
