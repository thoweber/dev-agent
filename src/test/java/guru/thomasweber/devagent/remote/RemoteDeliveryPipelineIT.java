package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import guru.thomasweber.devagent.cognitive.CodeRabbitTriageAiService;
import guru.thomasweber.devagent.cognitive.RemoteRemediationAiService;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.model.PullRequestRef;
import guru.thomasweber.devagent.model.RemoteDeliveryOutcome;
import guru.thomasweber.devagent.model.ReviewTriageAction;
import guru.thomasweber.devagent.model.ReviewTriageDecision;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.TokenDeltaEvent;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.model.WorktreeAllocation;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.testutil.PullRequestRefMother;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import guru.thomasweber.devagent.tool.CodeWorkspaceTools;
import guru.thomasweber.devagent.workspace.GitWorktreeService;
import guru.thomasweber.devagent.workspace.TargetDir;
import guru.thomasweber.devagent.workspace.ProcessResult;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import guru.thomasweber.devagent.workspace.UiEventDispatcher;
import guru.thomasweber.devagent.workspace.WorktreeExecutionContext;
import io.quarkus.test.InjectMock;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@QuarkusTest
class RemoteDeliveryPipelineIT {

    @TempDir
    Path tempDir;

    @Inject
    RemoteDeliveryOrchestrator orchestrator;

    @Inject
    DraftPullRequestService draftPullRequestService;

    @Inject
    GitWorktreeService gitWorktreeService;

    @Inject
    SubprocessExecutor subprocessExecutor;

    @Inject
    DevAgentConfigLoader configLoader;

    @Inject
    CodeWorkspaceTools codeWorkspaceTools;

    @Inject
    RemoteClientFactory remoteClientFactory;

    @Inject
    ObjectMapper mapper;

    @Inject
    Event<UiEvent> uiEvents;

    @Inject
    UiEventDispatcher uiEventDispatcher;

    @InjectMock
    GitHubRemoteResolver remoteResolver;

    @InjectMock
    RemoteCredentialsResolver credentialsResolver;

    @InjectMock
    RemoteRemediationAiService remediationAiService;

    @InjectMock
    CodeRabbitTriageAiService triageAiService;

    private HttpServer server;
    private int port;

    @BeforeEach
    void startMockRemoteServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stopMockRemoteServer() {
        server.stop(0);
    }

    @Test
    @DisplayName("Given clean CodeRabbit bot triage - when RemoteDeliveryOrchestrator delivers - then heals CI and Sonar, triages, promotes Ready last, and never merges")
    void givenCleanBotTriage_whenDeliver_thenExecutesFullCycle5AndPromotesReadyLast() throws Exception {
        RepoFixture fixture = createRepoFixture("TASK-IT-501", "metrics-endpoint");
        List<String> requestedPaths = new CopyOnWriteArrayList<>();
        AtomicReference<String> signedAuthHeader = new AtomicReference<>();
        AtomicBoolean readyPromoted = new AtomicBoolean(false);
        AtomicInteger sonarPolls = new AtomicInteger();

        registerServerEndpoints(fixture.initialSha(), requestedPaths, signedAuthHeader, readyPromoted, sonarPolls, false);

        mockAiSuccess();
        DevAgentConfig config = buildTestDeliveryConfig();
        WorktreeState initialState = WorktreeStateMother.builder("TASK-IT-501")
            .branch(fixture.allocation().branch())
            .worktreePath(fixture.allocation().worktreePath())
            .build();

        RemoteDeliveryOutcome outcome = WorktreeExecutionContext.runInWorktree(
            fixture.allocation().worktreePath(),
            () -> orchestrator.deliver(
                RemoteDeliveryOrchestrator.DeliveryRequest.builder()
                    .repoRoot(fixture.repoRoot())
                    .worktreePath(fixture.allocation().worktreePath())
                    .state(initialState)
                    .instruction("Add metrics endpoint")
                    .baseCommit(fixture.allocation().baseCommit().orElse(null))
                    .targetDir(TargetDir.DEFAULT)
                    .offline(false)
                    .config(config)
                    .build()
            )
        );

        assertThat(outcome.executed()).isTrue();
        assertThat(outcome.deliverySucceeded()).isTrue();
        assertThat(outcome.skipped()).isFalse();
        assertThat(outcome.promotedReady()).isTrue();
        assertThat(outcome.ciRemediationTurns()).isEqualTo(1);
        assertThat(outcome.sonarFixesApplied()).isEqualTo(1);
        assertThat(outcome.resolvedThreads()).isEqualTo(1);
        assertThat(outcome.deferredHumanThreads()).isZero();
        assertThat(outcome.humanInterventionRequired()).isFalse();
        assertThat(readyPromoted.get()).isTrue();
        assertThat(signedAuthHeader.get()).isNull();
        assertThat(requestedPaths).noneMatch(path -> path.endsWith("/merge"));
    }

    @Test
    @DisplayName("Given human override comment on PR thread - when RemoteDeliveryOrchestrator delivers - then holds PR in Draft and completes without error")
    void givenHumanOverrideThread_whenDeliver_thenHoldsDraftAndCompletesCleanly() throws Exception {
        RepoFixture fixture = createRepoFixture("TASK-IT-502", "human-hold");
        List<String> requestedPaths = new CopyOnWriteArrayList<>();
        AtomicReference<String> signedAuthHeader = new AtomicReference<>();
        AtomicBoolean readyPromoted = new AtomicBoolean(false);
        AtomicInteger sonarPolls = new AtomicInteger();

        registerServerEndpoints(fixture.initialSha(), requestedPaths, signedAuthHeader, readyPromoted, sonarPolls, true);

        mockAiSuccess();
        DevAgentConfig config = buildTestDeliveryConfig();
        WorktreeState initialState = WorktreeStateMother.builder("TASK-IT-502")
            .branch(fixture.allocation().branch())
            .worktreePath(fixture.allocation().worktreePath())
            .build();

        RemoteDeliveryOutcome outcome = WorktreeExecutionContext.runInWorktree(
            fixture.allocation().worktreePath(),
            () -> orchestrator.deliver(
                RemoteDeliveryOrchestrator.DeliveryRequest.builder()
                    .repoRoot(fixture.repoRoot())
                    .worktreePath(fixture.allocation().worktreePath())
                    .state(initialState)
                    .instruction("Add health endpoint")
                    .baseCommit(fixture.allocation().baseCommit().orElse(null))
                    .targetDir(TargetDir.DEFAULT)
                    .offline(false)
                    .config(config)
                    .build()
            )
        );

        assertThat(outcome.executed()).isTrue();
        assertThat(outcome.deliverySucceeded()).isTrue();
        assertThat(outcome.promotedReady()).isFalse();
        assertThat(outcome.humanInterventionRequired()).isTrue();
        assertThat(outcome.resolvedThreads()).isEqualTo(1);
        assertThat(outcome.deferredHumanThreads()).isEqualTo(1);
        assertThat(readyPromoted.get()).isFalse();
    }

    @Test
    @DisplayName("Given real Quarkus GraphQL client receiving errors array - when promoting PR - then redacts tokens and throws RemoteException")
    void givenGraphQlWireErrors_whenPromoteToReady_thenThrowsRedactedRemoteException() {
        server.createContext("/graphql", exchange ->
            writeJson(exchange, 200, "{\"errors\":[{\"message\":\"Denied token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234\"}]}")
        );
        GitHubCoordinate coord = GitHubCoordinate.builder()
            .host("127.0.0.1")
            .owner("thoweber")
            .repo("dev-agent")
            .apiBaseUrl("http://127.0.0.1:" + port)
            .graphqlUrl("http://127.0.0.1:" + port + "/graphql")
            .build();
        PullRequestRef draft = PullRequestRefMother.draft(42L);

        assertThatThrownBy(() -> draftPullRequestService.promoteToReadyForReview(coord, "tok", draft))
            .isInstanceOf(RemoteException.class)
            .hasMessageNotContaining("ghp_1234567890")
            .hasMessageContaining("promote PR #42");

        assertThat(remoteClientFactory.createGitHubRestClient("https://api.github.com")).isNotNull();
        assertThat(remoteClientFactory.createNoRedirectGitHubRestClient("https://api.github.com")).isNotNull();
        assertThat(remoteClientFactory.createGitHubGraphQlClient("https://api.github.com/graphql")).isNotNull();
        assertThat(remoteClientFactory.createSonarCloudRestClient("https://sonarcloud.io")).isNotNull();
    }

    private record RepoFixture(Path repoRoot, WorktreeAllocation allocation, String initialSha) {}

    private DevAgentConfig buildTestDeliveryConfig() {
        return configLoader.loadFromYaml("""
            agent:
              delivery:
                github:
                  target-branch: "main"
                  draft: true
                  labels: ["dev-agent"]
                  api-base-url: "http://127.0.0.1:%d"
                ci:
                  enabled: true
                  timeout: "1m"
                  poll-interval: "10ms"
                sonar:
                  enabled: true
                  project-key: "thoweber_dev-agent"
                  host-url: "http://127.0.0.1:%d"
                coderabbit:
                  enabled: true
                  max-bot-turns: 2
                  poll-timeout: "1m"
                  poll-interval: "10ms"
              budget:
                max-self-healing-retries: 3
            """.formatted(port, port));
    }

    private RepoFixture createRepoFixture(String taskId, String slug) throws Exception {
        Path bareOrigin = Files.createDirectories(tempDir.resolve(taskId + "-origin.git"));
        Path repoRoot = Files.createDirectories(tempDir.resolve(taskId + "-repo"));
        runGit(bareOrigin, "init", "--bare");
        runGit(repoRoot, "init");
        runGit(repoRoot, "config", "user.email", "it@dev-agent.local");
        runGit(repoRoot, "config", "user.name", "Dev Agent IT");

        Files.createDirectories(repoRoot.resolve("src/main/java"));
        Files.writeString(repoRoot.resolve("src/main/java/App.java"), "class App { int broken = 0; }\n");
        Files.createDirectories(repoRoot.resolve("docs/adr"));
        Files.writeString(repoRoot.resolve("docs/adr/ADR-003-workspace-path-jail.md"), "# ADR-003\n* **Status:** Accepted\nUse RepoPath.\n");
        Files.createDirectories(repoRoot.resolve(".agents"));
        Files.writeString(repoRoot.resolve(".agents/dev-agent.yaml"), """
            agent:
              delivery:
                github:
                  target-branch: "main"
                  draft: true
                  labels: ["dev-agent"]
                ci:
                  enabled: true
                  timeout: "1m"
                  poll-interval: "10ms"
                sonar:
                  enabled: true
                  project-key: "thoweber_dev-agent"
                coderabbit:
                  enabled: true
                  max-bot-turns: 2
                  poll-timeout: "1m"
                  poll-interval: "10ms"
              budget:
                max-self-healing-retries: 3
            """);

        runGit(repoRoot, "add", ".");
        runGit(repoRoot, "commit", "-m", "Initial commit");
        runGit(repoRoot, "remote", "add", "origin", "https://github.com/thoweber/dev-agent.git");
        runGit(repoRoot, "remote", "set-url", "--push", "origin", bareOrigin.toString());

        WorktreeAllocation allocation = gitWorktreeService.allocateWorktree(
            repoRoot, taskId, slug, configLoader.loadForWorkspace(repoRoot).isolation(), "target-agent"
        );
        String initialSha = gitWorktreeService.resolveCurrentCommit(allocation.worktreePath());
        return new RepoFixture(repoRoot, allocation, initialSha);
    }

    private void mockAiSuccess() {
        GitHubRemoteResolver realResolver = new GitHubRemoteResolver(subprocessExecutor);
        when(remoteResolver.resolve(any(), any())).thenAnswer(inv -> realResolver.resolve(inv.getArgument(0), inv.getArgument(1)));
        when(credentialsResolver.resolveGitHubToken()).thenReturn(Optional.of("ghp_integrationToken12345678901234567890"));
        when(credentialsResolver.resolveSonarToken()).thenReturn(Optional.of("squ_integrationToken123"));

        when(remediationAiService.remediateCiFailure(anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                codeWorkspaceTools.replaceInWorkspaceFile("src/main/java/App.java", "int broken = 0;", "int fixed = 1;");
                return "Fixed compilation error";
            });
        when(remediationAiService.remediateSonarIssues(anyString(), anyString(), anyString()))
            .thenAnswer(_ -> {
                codeWorkspaceTools.replaceInWorkspaceFile("src/main/java/App.java", "int fixed = 1;", "final int fixed = 1;");
                return "Fixed Sonar issue";
            });
        when(triageAiService.classify(anyString(), anyString()))
            .thenReturn(ReviewTriageDecision.builder()
                .action(ReviewTriageAction.REBUT_WITH_ADR)
                .summary("Governed by ADR-003")
                .replyBody("Symlinks are prohibited by ADR-003.")
                .citedAdrId("ADR-003")
                .build());
    }

    private void registerServerEndpoints(
        String initialSha,
        List<String> requestedPaths,
        AtomicReference<String> signedAuthHeader,
        AtomicBoolean readyPromoted,
        AtomicInteger sonarPolls,
        boolean includeHumanThread
    ) {
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            requestedPaths.add(method + " " + path);

            if ("GET".equals(method) && path.equals("/repos/thoweber/dev-agent/pulls")) {
                writeJson(exchange, 200, "[]");
                return;
            }
            if ("POST".equals(method) && path.equals("/repos/thoweber/dev-agent/pulls")) {
                writeJson(exchange, 201, """
                    {"number":42,"node_id":"PR_kwDO42","html_url":"http://127.0.0.1:%d/pr/42","draft":true,"head":{"ref":"feature/TASK-IT","sha":"%s"}}
                    """.formatted(port, initialSha));
                return;
            }
            if ("POST".equals(method) && path.equals("/repos/thoweber/dev-agent/issues/42/labels")) {
                writeJson(exchange, 200, "[]");
                return;
            }
            if ("GET".equals(method) && path.startsWith("/repos/thoweber/dev-agent/commits/") && path.endsWith("/check-runs")) {
                boolean isInitialSha = path.contains("/" + initialSha + "/");
                if (isInitialSha) {
                    writeJson(exchange, 200, """
                        {"total_count":1,"check_runs":[{"id":701,"name":"build","status":"completed","conclusion":"failure","details_url":"http://127.0.0.1:%d/runs/701"}]}
                        """.formatted(port));
                } else {
                    writeJson(exchange, 200, """
                        {"total_count":1,"check_runs":[{"id":702,"name":"build","status":"completed","conclusion":"success","details_url":"http://127.0.0.1:%d/runs/702"}]}
                        """.formatted(port));
                }
                return;
            }
            if ("GET".equals(method) && path.equals("/repos/thoweber/dev-agent/actions/jobs/701/logs")) {
                exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/signed/701.log");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            if ("GET".equals(method) && path.equals("/signed/701.log")) {
                signedAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] bytes = "[ERROR] /work/App.java:[1,17] broken symbol\n".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
                return;
            }
            if ("GET".equals(method) && path.equals("/api/qualitygates/project_status")) {
                String status = "OK";
                if (sonarPolls.getAndIncrement() == 0) {
                    status = "ERROR";
                }
                writeJson(exchange, 200, "{\"projectStatus\":{\"status\":\"" + status + "\"}}");
                return;
            }
            if ("GET".equals(method) && path.equals("/api/issues/search")) {
                writeJson(exchange, 200, """
                    {"total":1,"p":1,"ps":100,"issues":[{"key":"AY-1","rule":"java:S1144","severity":"MAJOR","component":"thoweber_dev-agent:src/main/java/App.java","line":1,"message":"Make field final"}]}
                    """);
                return;
            }
            if ("GET".equals(method) && path.endsWith("/statuses")) {
                writeJson(exchange, 200, "[{\"state\":\"success\",\"context\":\"CodeRabbit\",\"description\":\"Review completed\"}]");
                return;
            }
            if ("GET".equals(method) && path.equals("/repos/thoweber/dev-agent/issues/42/comments")) {
                writeJson(exchange, 200, "[]");
                return;
            }
            if ("POST".equals(method) && path.equals("/graphql")) {
                String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (reqBody.contains("markPullRequestReadyForReview")) {
                    readyPromoted.set(true);
                    writeJson(exchange, 200, "{\"data\":{\"markPullRequestReadyForReview\":{\"pullRequest\":{\"isDraft\":false}}}}");
                    return;
                }
                if (reqBody.contains("reviewThreads")) {
                    writeJson(exchange, 200, buildReviewThreadsJson(includeHumanThread));
                    return;
                }
                writeJson(exchange, 200, "{\"data\":{}}");
                return;
            }
            writeJson(exchange, 404, "{\"error\":\"unhandled endpoint\"}");
        });
    }

    private String buildReviewThreadsJson(boolean includeHumanThread) throws IOException {
        ObjectNode root = mapper.createObjectNode();
        ObjectNode conn = root.putObject("data").putObject("repository").putObject("pullRequest").putObject("reviewThreads");
        conn.putObject("pageInfo").put("hasNextPage", false).putNull("endCursor");
        ArrayNode nodes = conn.putArray("nodes");

        ObjectNode botThread = nodes.addObject();
        botThread.put("id", "PRRT_BOT");
        botThread.put("isResolved", false);
        botThread.put("isOutdated", false);
        botThread.put("path", "src/main/java/App.java");
        botThread.put("line", 1);
        botThread.put("originalLine", 1);
        ObjectNode botComments = botThread.putObject("comments");
        botComments.putObject("pageInfo").put("hasNextPage", false).putNull("endCursor");
        ObjectNode bc = botComments.putArray("nodes").addObject();
        bc.put("id", "C1").put("body", "Use symlink for fast access").put("createdAt", "2026-12-03T12:00:00Z");
        bc.putObject("author").put("login", "coderabbitai[bot]").put("__typename", "Bot");

        if (includeHumanThread) {
            ObjectNode humanThread = nodes.addObject();
            humanThread.put("id", "PRRT_HUMAN");
            humanThread.put("isResolved", false);
            humanThread.put("isOutdated", false);
            humanThread.put("path", "src/main/java/App.java");
            humanThread.put("line", 1);
            humanThread.put("originalLine", 1);
            ObjectNode humanComments = humanThread.putObject("comments");
            humanComments.putObject("pageInfo").put("hasNextPage", false).putNull("endCursor");
            ObjectNode hc = humanComments.putArray("nodes").addObject();
            hc.put("id", "C2").put("body", "Hold on, let me double check").put("createdAt", "2026-12-03T12:01:00Z");
            hc.putObject("author").put("login", "maintainer").put("__typename", "User");
        }

        return mapper.writeValueAsString(root);
    }

    private static void writeJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private void runGit(Path dir, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        ProcessResult result = subprocessExecutor.execute(cmd, dir, Duration.ofSeconds(10));
        assertThat(result.isSuccess()).as("git %s failed: %s", String.join(" ", args), result.stdErr()).isTrue();
    }

    @Test
    @DisplayName("Given Quarkus CDI Event<UiEvent> - when fired with raw credential - then UiEventDispatcher @Observes scrubs before sink delivery")
    void givenQuarkusCdiUiEvent_whenFired_thenDispatcherObservesAndScrubs() {
        List<UiEvent> observed = new CopyOnWriteArrayList<>();
        Consumer<UiEvent> sink = observed::add;
        uiEventDispatcher.registerSink(sink);
        try {
            uiEvents.fire(UiEvent.tokenDelta(
                TaskId.of("TASK-CDI-1"), "CODER", "qwen", "token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234"
            ));
            assertThat(observed)
                .singleElement()
                .isInstanceOfSatisfying(TokenDeltaEvent.class, token -> {
                    assertThat(token.taskId()).isEqualTo(TaskId.of("TASK-CDI-1"));
                    assertThat(token.deltaText()).contains("***REDACTED").doesNotContain("ghp_1234567890");
                });
        } finally {
            uiEventDispatcher.unregisterSink(sink);
        }
    }
}
