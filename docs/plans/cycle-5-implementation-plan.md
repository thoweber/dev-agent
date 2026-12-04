# Cycle 5A Implementation Plan: Remote Quality Gates & Automated Review

> **Status:** **DONE (Phase 5A — Remote Quality Gates)** on `feature/TASK-011-cycle5-remote-quality-gates` (merged in PR `#12`).  
> Remaining Cycle 5 deliverables (cognitive loop wiring, Error Prone & OSV.dev quick wins, typed UI events, and `conductPostMortem` learning loop) continue in [Cycle 5B Implementation Plan](cycle-5b-cognitive-and-learning-plan.md).

## Goal Description

Implement **Cycle 5 (Remote Quality Gates & Automated Review)** as specified in [ARCHITECTURE.md](../../ARCHITECTURE.md), connecting the isolated Git worktree execution engine from Cycle 4 (`FeatureCommand`, `WorkerCommand`, `WorktreeTaskExecutor`) to remote GitHub Pull Requests, GitHub Actions CI self-healing, SonarCloud Quality Gate remediation, and a CodeRabbit review triage state machine.

Specifically, Cycle 5 delivers:
1. **Automatic Draft PR Lifecycle & GraphQL Promotion**: Whenever `dev-agent feature` runs in a Git repository with a configured GitHub remote (and `--offline` is not set and a GitHub token is present), automatically pushes the `feature/{task-id}-{story-slug}` branch, idempotently opens or reuses a Draft Pull Request (`delivery.github.draft`, `target-branch`, `labels`), and promotes it to **Ready for Review** via the GitHub GraphQL `markPullRequestReadyForReview` mutation once CI and SonarCloud pass.
2. **Declarative Quarkus REST & GraphQL Clients (`quarkus-rest-client-jackson`)**: Adds `quarkus-rest-client-jackson` with `@RegisterRestClient` interfaces for GitHub REST (`GitHubRestClient`), GitHub GraphQL (`GitHubGraphQlClient`), and SonarCloud Web API (`SonarCloudRestClient`), instantiated dynamically via `QuarkusRestClientBuilder` with host/GHE resolution, secret-redacted error boundaries, and `@RegisterForReflection` DTOs in `guru.thomasweber.devagent.remote`.
3. **Jailed Workspace Tools & Cognitive Remediation (`CodeWorkspaceTools`, `RemoteRemediationAiService`, `CodeRabbitTriageAiService`)**: Introduces `@ApplicationScoped` `@Tool` file read/patch/write operations strictly constrained by `WorkspaceJailValidator` and `RepoPath` ([ADR-003](../../docs/adr/ADR-003-workspace-path-jail.md)), paired with LangChain4j `AiService`s backed by a `RemediationChatModelSupplier` supporting configured `ChatModel` beans and deterministic `LaunchMode.TEST` / offline stubs.
4. **Autonomous Maven CI & SonarCloud Self-Healing Loops**: Polls remote GitHub check-runs and downloads failing job logs without leaking `Authorization` headers across `302` redirects, scrubs/compacts logs via `RemoteLogSanitizer` (`SecretRedactionFilter` + `MavenOutputParser`), runs bounded self-healing patches guarded by `LoopCircuitBreaker` ([ADR-009](../../docs/adr/ADR-009-cache-and-circuit-breaker.md)), `BackendBuildService` local compile/test verification, and `ArchitectGatekeeper` diff audits; queries SonarCloud `/api/issues/search` on `ERROR` gates and pushes `fix(sonar): resolve <rule-id>` commits.
5. **CodeRabbit 3-Way Triage State Machine**: Polls CodeRabbit completion status, paginates `reviewThreads` and comments via GraphQL, enforces **Human Developer Override** (halting automation immediately when any non-bot human participates in a thread) and the **Bot Ping-Pong Breaker** (`delivery.coderabbit.max-bot-turns`, default `2`), classifies findings into `ACCEPT_AND_FIX`, `REBUT_WITH_ADR` (grounded in `AdrDiscoveryService` + `Bm25Retriever`), or `DISMISS`, and resolves threads exclusively via GraphQL node IDs (`resolveReviewThread`) to avoid HTTP 422 errors on shifted diffs.

```mermaid
flowchart TD
    EXEC["WorktreeTaskExecutor\n(Local Build Verified)"] --> ELIG{"Git Remote + Token\n& Not --offline?"}
    ELIG -->|"No"| SKIP["Skip Remote Delivery\n(Mark COMPLETED)"]
    ELIG -->|"Yes"| PUSH["GitWorktreeService.pushBranch\n(origin/feature/...)"]
    PUSH --> DRAFT["DraftPullRequestService\n(Open/Reuse Draft PR + Labels)"]
    DRAFT --> CI["RemoteCiHealingService\n(Poll Check-Runs, Bounded Retries)"]
    CI -->|"Failing Job"| LOG["Download Log (No Auth on 302)\n-> RemoteLogSanitizer + LoopCircuitBreaker"]
    LOG --> PATCH_CI["RemoteRemediationAiService\n(CodeWorkspaceTools + BackendBuildService + Gatekeeper)"]
    PATCH_CI -->|"Commit & Push"| CI
    CI -->|"CI Passed"| SONAR{"SonarCloud Enabled?"}
    SONAR -->|"Yes: ERROR"| PATCH_SONAR["SonarCloudRemediationService\n(fix(sonar): resolve rule-id)"]
    PATCH_SONAR -->|"Commit & Push"| CI
    SONAR -->|"OK or Disabled"| PROMOTE["GitHub GraphQL\nmarkPullRequestReadyForReview"]
    PROMOTE --> CR{"CodeRabbit Enabled?"}
    CR -->|"Yes"| TRIAGE["CodeRabbitTriageService\n(Paginated GraphQL Threads)"]
    TRIAGE -->|"Human in Thread or\nBot Turns >= Max"| DEFER["DEFER_TO_HUMAN\n(Leave Unresolved)"]
    TRIAGE -->|"ACCEPT_AND_FIX"| FIX["Patch + Local Test + Push\n+ Reply & resolveReviewThread"]
    TRIAGE -->|"REBUT_WITH_ADR / DISMISS"| REPLY["Reply Citing ADR / Explanation\n+ resolveReviewThread"]
    FIX -->|"New Commit Pushed"| CI
    DEFER --> HANDOFF["Terminal Hand-Off Summary\n(STRICTLY NO MERGE)"]
    REPLY --> HANDOFF
    CR -->|"No"| HANDOFF
```

---

## User Review Required

> [!IMPORTANT]
> **Graceful Skip Policy for Automatic `feature` Remote Delivery:**
> Because `dev-agent feature` will automatically push and open a Draft PR whenever a Git remote is configured, `RemoteDeliveryOrchestrator` must avoid breaking local-only repositories, offline runs, and existing automated test suites (`DetachedWorkerIT`, `GitWorktreeIntegrationIT`, `FeatureCommandTest`). Remote delivery will therefore execute **only when all four preconditions hold**:
> 1. `--offline` is `false`
> 2. The workspace is a Git repository with a configured `origin` remote pointing to a GitHub host (or explicit `agent.delivery.github.api-base-url` override)
> 3. A GitHub credential (`GITHUB_TOKEN` or `GH_TOKEN`) is available in the environment
> 4. `agent.delivery.ci.enabled` or `agent.delivery.github.draft` delivery pipeline is active (skipping cleanly with a clear log/socket message when no token or remote is present).

> [!IMPORTANT]
> **Strict Merge Prohibition Invariant (Maintainer Authority):**
> Per `AGENTS.md` Directive 18 and [03-quality-and-slas.md](../../.agents/rules/03-quality-and-slas.md), `dev-agent` will **never** merge a Pull Request (`gh pr merge` or GitHub merge endpoint). The workflow terminates after promoting the PR to Ready for Review, resolving automated bot threads (or deferring human threads), and printing a structured hand-off summary for the developer.

> [!IMPORTANT]
> **ArchUnit Native Reflection & Encapsulation Compliance:**
> `AgentArchitectureTest.recordsAndEntitiesMustRegisterReflection` enforces `@RegisterForReflection` on every top-level non-interface class in `..model..`, `..entity..`, `..remote..`, and `..gui..`, and `recordsWithFourOrMoreFieldsMustProvideBuilder` enforces `@Builder(toBuilder = true)` on every record with $\ge 4$ fields. All DTOs and concrete classes in `guru.thomasweber.devagent.remote` and `guru.thomasweber.devagent.model` will carry these annotations, and `StatusCommand`, `LogsCommand`, and `MetricsCommand` will remain strictly isolated from `..entity..` and `..remote..`.

---

## Proposed Changes

### Component 1: Dependencies, Configuration Schema & Domain Models

Add `quarkus-rest-client-jackson`, extend `DevAgentConfig` with optional GitHub/SonarCloud API host overrides (for GHE and hermetic local mock servers), and define immutable `@RegisterForReflection` domain records in `model/`.

#### [MODIFY] [pom.xml](../../pom.xml)
Add the BOM-managed Quarkus REST Client Jackson dependency:
```xml
        <!-- Declarative Reactive REST & GraphQL Clients -->
        <dependency>
            <groupId>io.quarkus</groupId>
            <artifactId>quarkus-rest-client-jackson</artifactId>
        </dependency>
```

#### [MODIFY] [DevAgentConfig.java](../../src/main/java/guru/thomasweber/devagent/config/DevAgentConfig.java)
Extend `GithubConfig` and `SonarConfig` with default-backed API endpoint settings so GHE, custom SonarQube instances, and integration test mock servers can override endpoints cleanly:
```java
        interface GithubConfig {
            @WithDefault("main")
            @WithName("target-branch")
            String targetBranch();

            @WithDefault("true")
            @WithName("draft")
            boolean draft();

            @WithName("labels")
            Optional<List<String>> labels();

            @WithDefault("https://api.github.com")
            @WithName("api-base-url")
            String apiBaseUrl();
        }
...
        interface SonarConfig {
            @WithDefault("false")
            @WithName("enabled")
            boolean enabled();

            @WithName("project-key")
            Optional<String> projectKey();

            @WithDefault("https://sonarcloud.io")
            @WithName("host-url")
            String hostUrl();
        }
```

#### [NEW] `guru.thomasweber.devagent.model` Value Objects & Enums
All classes annotated `@RegisterForReflection`, with `@Builder(toBuilder = true)` on every record having $\ge 4$ components:
- **`GitHubCoordinate.java`**: `(String host, String owner, String repo, String apiBaseUrl, String graphqlUrl)` — normalized remote coordinate derived from `remote.origin.url`.
- **`PullRequestRef.java`**: `(long number, String nodeId, String url, String headBranch, String baseBranch, boolean draft)` — GitHub PR reference supporting GraphQL node mutations (`nodeId`).
- **`CiCheckStatus.java`**: enum `PENDING`, `PASSED`, `FAILED`, `TIMED_OUT`.
- **`CiCheckRun.java`**: `(long id, String name, String status, String conclusion, String detailsUrl, String logExcerpt)`.
- **`SonarIssue.java`**: `(String key, String rule, String severity, String component, Integer line, String message)`.
- **`SonarQualityGateResult.java`**: `(String status, List<SonarIssue> issues)` (defensive `List.copyOf` in compact constructor).
- **`ReviewTriageAction.java`**: enum `ACCEPT_AND_FIX`, `REBUT_WITH_ADR`, `DISMISS`, `DEFER_TO_HUMAN`.
- **`ReviewComment.java`**: `(String id, String authorLogin, boolean botAuthor, String body, Instant createdAt)`.
- **`ReviewThread.java`**: `(String threadId, boolean resolved, boolean outdated, String path, Integer line, Integer originalLine, List<ReviewComment> comments)` (defensive `List.copyOf`).
- **`ReviewTriageDecision.java`**: `(ReviewTriageAction action, String summary, String replyBody, String citedAdrId, String targetFilePath)`.
- **`RemoteDeliveryOutcome.java`**: `(boolean executed, boolean skipped, String skipReason, PullRequestRef pullRequest, boolean promotedReady, boolean humanInterventionRequired, int ciRemediationTurns, int sonarFixesApplied, int resolvedThreads, int deferredHumanThreads, String summaryMessage)`.
- **`DeliveryDuration.java`**: pure utility parsing YAML duration strings (`"20m"`, `"20s"`, `"PT45S"`) into `java.time.Duration` with explicit bounds validation.

---

### Component 2: Declarative REST & GraphQL Clients (`guru.thomasweber.devagent.remote`)

Create the declarative REST/GraphQL client interfaces, reflection-registered JSON DTOs, environment credential provider, and `RemoteClientFactory`.

> [!NOTE]
> All concrete top-level DTO and helper classes in `guru.thomasweber.devagent.remote` will be annotated with `@RegisterForReflection` (and `@JsonIgnoreProperties(ignoreUnknown = true)` on deserialized payloads) to guarantee native GraalVM compatibility and ArchUnit compliance.

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/GitHubRestClient.java`
`@RegisterRestClient` declarative interface targeting GitHub REST v3:
- `GET /repos/{owner}/{repo}/pulls` (query open PR by `head=<owner>:<branch>` and `state=open`)
- `POST /repos/{owner}/{repo}/pulls` (create Draft PR)
- `POST /repos/{owner}/{repo}/issues/{issueNumber}/labels` (apply configured labels)
- `GET /repos/{owner}/{repo}/commits/{ref}/check-runs` (poll check-runs with `per_page=100`)
- `GET /repos/{owner}/{repo}/commits/{ref}/statuses` (inspect `"CodeRabbit"` commit status)
- `GET /repos/{owner}/{repo}/issues/{issueNumber}/comments` (inspect CodeRabbit status summary comments)
- `GET /repos/{owner}/{repo}/actions/jobs/{jobId}/logs` (returns `Response` to capture `302` redirect `Location` or inline text)

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/GitHubGraphQlClient.java`
`@RegisterRestClient` declarative interface targeting `/graphql`:
- `POST /` accepting `GitHubDtos.GraphQlRequest(String query, Map<String, Object> variables)` and returning `JsonNode`.
- Used for:
  1. `MarkPrReady` mutation (`markPullRequestReadyForReview`)
  2. Paginated `reviewThreads(first: 100, after: $cursor)` and nested `comments(first: 100, after: $cursor)` queries
  3. `addPullRequestReviewThreadReply` mutation
  4. `resolveReviewThread(input: {threadId: $threadId})` mutation

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/SonarCloudRestClient.java`
`@RegisterRestClient` declarative interface targeting `/api`:
- `GET /qualitygates/project_status` (`projectKey`, `pullRequest`, `branch`)
- `GET /issues/search` (`componentKeys`, `pullRequest`, `resolved=false`, `ps=100`, `p=<page>`)

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/GitHubDtos.java` & `SonarCloudDtos.java`
`@RegisterForReflection` records (`@Builder(toBuilder = true)` where $\ge 4$ fields) encapsulating all request/response payloads (`CreatePullRequestRequest`, `PullRequestResponse`, `CheckRunsResponse`, `CheckRunItem`, `CommitStatusResponse`, `IssueCommentResponse`, `GraphQlRequest`, `SonarQualityGateResponse`, `SonarIssuesSearchResponse`, `SonarIssueItem`, etc.).

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/RemoteClientFactory.java`
`@ApplicationScoped` & `@RegisterForReflection` factory:
- Builds clients via `QuarkusRestClientBuilder.newBuilder().baseUri(...).connectTimeout(...).readTimeout(...)` with dynamic `Authorization` headers (`Bearer <token>` for GitHub, `Basic <base64(token + ":")>` for SonarCloud).
- Provides `downloadJobLogSafely(GitHubCoordinate coord, long jobId, String token)`: invokes `GET /actions/jobs/{jobId}/logs`; if `302/301/307/308` redirect is returned, fetches the `Location` target via a **new** unauthenticated `QuarkusRestClientBuilder` / `HttpClient` call (never leaking the GitHub PAT to S3/Azure blob storage!) and enforces a bounded read limit (`10 MB` max) before passing to `RemoteLogSanitizer`.

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/GitHubRemoteResolver.java`
`@ApplicationScoped` & `@RegisterForReflection` service:
- Resolves `origin` remote URL via `SubprocessExecutor` (`git config --get remote.origin.url`).
- Parses SCP (`git@github.com:owner/repo.git`), SSH (`ssh://...`), and HTTPS URLs cleanly (reusing host/path normalization conventions from `ProjectIdResolver`), rejecting non-GitHub hosts unless `delivery.github.api-base-url` is explicitly configured.
- Resolves `GITHUB_TOKEN` / `GH_TOKEN` and `SONAR_TOKEN` through an injectable `Function<String, String>` environment lookup (default `System::getenv`) for hermetic unit testing.

---

### Component 3: Jailed Code Workspace Tools & Cognitive Remediation AiServices

Provide safe, `RepoPath`-enforced code modification tools and LangChain4j `AiService`s for CI failure repair, SonarCloud issue remediation, and CodeRabbit review triage.

#### [NEW] `src/main/java/guru/thomasweber/devagent/tool/CodeWorkspaceTools.java`
`@ApplicationScoped` LangChain4j `@Tool` bean strictly anchored on `WorkspaceContextResolver.getJailValidator()` (which honors `WorktreeExecutionContext`):
- `@Tool("Read a file within the active workspace jail")` `String readWorkspaceFile(@P("Relative path inside workspace") String relativePath)`: validates via `validateAndResolve` and reads bounded via `PathGuard.readRegularFileBounded(...)`. Never runs `SecretRedactionFilter` on source/test files ([ADR-008](../../docs/adr/ADR-008-context-aware-secret-redaction.md)).
- `@Tool("Replace an exact snippet in an existing file inside the active workspace jail")` `String replaceInWorkspaceFile(String relativePath, String targetSnippet, String replacementSnippet)`: validates via `validateForWrite(relativePath)` to obtain strongly-typed `RepoPath` ([ADR-003](../../docs/adr/ADR-003-workspace-path-jail.md)), verifies the target snippet matches unambiguously (throwing/returning diagnostic if missing or ambiguous), and writes atomically via `PathGuard.writeOwnerOnlyAtomically(repoPath.toPath(), updated)`.
- `@Tool("Write or create a file inside the active workspace jail")` `String writeWorkspaceFile(String relativePath, String content)`: validates to `RepoPath` and writes atomically via `PathGuard.writeOwnerOnlyAtomically`.
- `@Tool("List regular files under a relative workspace directory")` `List<String> listWorkspaceFiles(String relativeDir, int maxResults)`: validates directory inside jail and skips `.git`, `target`, `target-agent`, `.cache-agent`.

#### [NEW] `src/main/java/guru/thomasweber/devagent/cognitive/RemediationChatModelSupplier.java`
`@ApplicationScoped` `Supplier<ChatModel>` mirroring `GatekeeperChatModelSupplier`:
- Resolves an active `ChatModel` CDI bean when configured via `Instance<ChatModel>`.
- In `LaunchMode.TEST`, provides a deterministic JSON/no-op stub `ChatModel` for hermetic Quarkus tests.
- In production without a configured `ChatModel`, returns an explicit non-approved/error payload rather than failing CDI bootstrap.

#### [NEW] `src/main/java/guru/thomasweber/devagent/cognitive/RemoteRemediationAiService.java`
`@RegisterAiService(chatLanguageModelSupplier = RemediationChatModelSupplier.class, tools = { CodeWorkspaceTools.class, BackendBuildTool.class })`:
- Zero-knowledge `@SystemMessage` using dynamic `{rulesContext}` and `{retrievedAdrs}` template variables and explicit untrusted-data XML delimiters (`<ci_log>`, `<sonar_issues>`, `<review_thread>`):
  - `String remediateCiFailure(@V("ciFailureLog") String ciFailureLog, @V("rulesContext") String rulesContext, @V("retrievedAdrs") String retrievedAdrs)`
  - `String remediateSonarIssues(@V("sonarIssues") String sonarIssues, @V("rulesContext") String rulesContext, @V("retrievedAdrs") String retrievedAdrs)`
  - `String applyReviewFix(@V("reviewThread") String reviewThread, @V("rulesContext") String rulesContext, @V("retrievedAdrs") String retrievedAdrs)`

#### [NEW] `src/main/java/guru/thomasweber/devagent/cognitive/CodeRabbitTriageAiService.java`
`@RegisterAiService(chatLanguageModelSupplier = GatekeeperChatModelSupplier.class)`:
- Evaluates an untrusted `<review_thread>` against `<evaluation_data>` (`{retrievedAdrs}`), returning structured JSON mapped to `ReviewTriageDecision` (`ACCEPT_AND_FIX`, `REBUT_WITH_ADR`, `DISMISS`).

---

### Component 4: Remote Delivery, CI/SonarCloud Self-Healing & CodeRabbit Triage Services

#### [MODIFY] [GitWorktreeService.java](../../src/main/java/guru/thomasweber/devagent/workspace/GitWorktreeService.java)
Add remote Git operations executed via `SubprocessExecutor` with `SecretRedactionFilter`-scrubbed error messages:
- `boolean hasRemote(Path repoRoot, String remoteName)` (`git remote get-url <remoteName>`)
- `void pushBranch(Path worktreePath, String branchName)` (`git push -u origin <branchName>`, validating `BranchName.of(branchName)` and scrubbing stderr before throwing `WorkspaceException`)
- `String resolveCurrentCommit(Path worktreePath)` (`git rev-parse HEAD`)
- `String computeDiffAgainstBase(Path worktreePath, String baseBranchOrCommit)` (`git diff <base>` for `ArchitectGatekeeper` invariant checks before pushing remediation commits)

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/RemoteLogSanitizer.java`
`@ApplicationScoped` & `@RegisterForReflection`:
- Strips ANSI escape sequences and GitHub Actions timestamps (`^\d{4}-\d{2}-\d{2}T[\d:.]+Z\s?`), passes output through `MavenOutputParser.parse(...)` to extract failing compilation/Surefire errors, and scrubs credentials with `SecretRedactionFilter.sanitize(...)` into a bounded `SanitizedOutput` / `SanitizedLog` payload (capped to keep remediation prompts concise).

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/DraftPullRequestService.java`
`@ApplicationScoped` & `@RegisterForReflection`:
- `PullRequestRef ensureDraftPullRequest(Path worktreePath, GitHubCoordinate coord, String token, String headBranch, DevAgentConfig.GithubConfig githubConfig, String taskId, String story)`:
  1. Checks `GET /repos/{owner}/{repo}/pulls?head={owner}:{headBranch}&state=open` to reuse an existing PR cleanly on resume/retry.
  2. Otherwise creates a PR via `POST /repos/{owner}/{repo}/pulls` with `draft = githubConfig.draft()`, `base = githubConfig.targetBranch()`, and secret-scrubbed title/body.
  3. Applies `githubConfig.labels()` if non-empty.
- `boolean promoteToReadyForReview(GitHubCoordinate coord, String token, PullRequestRef pr)`:
  - If `pr.draft()` is true, executes the `markPullRequestReadyForReview` GraphQL mutation using `pr.nodeId()` and returns `true`.

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/RemoteCiHealingService.java`
`@ApplicationScoped` & `@RegisterForReflection`:
- Polls GitHub check-runs (`GET /commits/{ref}/check-runs`) filtered by optional `delivery.ci.jobFilterRegex()` until all matching check-runs reach `completed` or `delivery.ci.timeout()` expires (polling every `delivery.ci.pollInterval()`).
- When matching check-runs fail, executes up to `budget.maxSelfHealingRetries()` (default `3`) turns:
  1. Downloads failing job log (`RemoteClientFactory.downloadJobLogSafely`) -> `RemoteLogSanitizer`.
  2. Feeds sanitized error into `LoopCircuitBreaker.recordFailure(taskId, sanitizedError, worktreePath)`. On `TRIP_AND_HALT`, stops remediation; on `ROLLBACK_AND_PIVOT`, resets to last clean commit and injects strategy-pivot context.
  3. Retrieves top ADRs via `AdrDiscoveryService` + `Bm25Retriever` and invokes `RemoteRemediationAiService.remediateCiFailure(...)`.
  4. Runs local `BackendBuildService.compile(...)` and `BackendBuildService.test(...)` + `ArchitectGatekeeper.evaluate(...)` on the resulting diff.
  5. Commits (`fix(ci): resolve remote build failure (attempt N)`) and pushes (`GitWorktreeService.pushBranch`), updating `headSha` and resetting the poll loop.

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/SonarCloudRemediationService.java`
`@ApplicationScoped` & `@RegisterForReflection`:
- Active when `delivery.sonar().enabled()` is true (resolving `projectKey` from `delivery.sonar().projectKey()` or `pom.xml` `<sonar.projectKey>` fallback).
- Polls `/api/qualitygates/project_status` for `pullRequest`.
- On `ERROR` (or `WARN`), fetches open PR issues via paginated `/api/issues/search` (respecting SonarCloud's 10,000-result cap), groups issues by rule/component, retrieves matching ADRs via `Bm25Retriever`, invokes `RemoteRemediationAiService.remediateSonarIssues(...)`, verifies locally with `BackendBuildService` + `ArchitectGatekeeper`, commits with message `fix(sonar): resolve <rule-id>`, pushes, and re-polls up to `budget.maxSelfHealingRetries()`.

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/CodeRabbitTriageService.java`
`@ApplicationScoped` & `@RegisterForReflection`:
- Active when `delivery.coderabbit().enabled()` is true.
- Polls CodeRabbit completion (via commit status context `"CodeRabbit"` and top-level PR issue comments checking `"Currently processing new changes in this PR"` / `"review in progress"`).
- Fetches paginated GraphQL `reviewThreads` (and nested comments).
- Processes each unresolved thread through the deterministic state machine:
  1. **Human Developer Override**: If any comment in `thread.comments()` is authored by a non-bot user (`!comment.botAuthor()`), immediately classifies as `DEFER_TO_HUMAN`, leaves thread unresolved, records `humanInterventionRequired = true`, and skips automated replies.
  2. **Bot Ping-Pong Breaker**: Counts prior bot-to-bot / agent replies in the thread; if turns $\ge$ `delivery.coderabbit().maxBotTurns()` (default `2`), stops and classifies as `DEFER_TO_HUMAN`.
  3. **3-Way AI Classification (`CodeRabbitTriageAiService`)** with ADR retrieval (`AdrDiscoveryService` + `Bm25Retriever`):
     - `ACCEPT_AND_FIX`: invokes `RemoteRemediationAiService.applyReviewFix(...)`, verifies locally via `BackendBuildService` (`compile` + `test`) + `ArchitectGatekeeper`, commits & pushes (`fix(review): address review feedback`), posts reply, and resolves via GraphQL `resolveReviewThread(input: {threadId: $threadId})`.
     - `REBUT_WITH_ADR`: posts technical rebuttal citing the ADR ID and resolves via GraphQL `resolveReviewThread`.
     - `DISMISS`: posts explanation and resolves via GraphQL `resolveReviewThread`.

#### [NEW] `src/main/java/guru/thomasweber/devagent/remote/RemoteDeliveryOrchestrator.java`
`@ApplicationScoped` & `@RegisterForReflection`:
- Orchestrates the complete Cycle 5 pipeline inside `WorktreeExecutionContext`:
  1. Evaluates eligibility (`!offline`, `gitWorktreeService.isGitRepository`, `gitWorktreeService.hasRemote(repoRoot, "origin")`, valid `GitHubCoordinate`, non-blank `GITHUB_TOKEN`/`GH_TOKEN`). Returns skipped `RemoteDeliveryOutcome` when any precondition is absent.
  2. Emits `TaskStatus.CI_POLLING` heartbeats via `StateSocketService` at each phase (`PR_OPENING`, `CI_POLLING`, `CI_REMEDIATION`, `SONAR_POLLING`, `SONAR_REMEDIATION`, `PR_PROMOTED`, `CODERABBIT_TRIAGE`) and records `StepAudit` entries via `TaskPersistenceService` using `SanitizedOutput` ([ADR-008](../../docs/adr/ADR-008-context-aware-secret-redaction.md)).
  3. Commits pending worktree changes if any, pushes branch, opens Draft PR (`DraftPullRequestService`), runs `RemoteCiHealingService`, runs `SonarCloudRemediationService`, promotes PR to Ready for Review, runs `CodeRabbitTriageService` (re-verifying CI/Sonar if CodeRabbit fixes pushed a new commit), and returns `RemoteDeliveryOutcome` with a clear maintainer hand-off summary (never merging).

---

### Component 5: CLI, Executor & ArchUnit Integration

#### [MODIFY] [WorktreeTaskExecutor.java](../../src/main/java/guru/thomasweber/devagent/workspace/WorktreeTaskExecutor.java)
- Add `boolean offline` and `PrintWriter out` to `ExecutionRequest` (retaining existing 6-arg constructor overload alongside the 7-arg `@Inject` constructor including `RemoteDeliveryOrchestrator` so existing unit tests stay green).
- Inside `WorktreeExecutionContext.runInWorktree(...)`, after `verifyWorkspaceBuild` passes, invoke `remoteDeliveryOrchestrator.deliver(...)` (when `offline == false`).
- If remote delivery fails (e.g., CI/Sonar remediation exhausted), transition to `TaskStatus.FAILED` and retain the worktree; if succeeded or gracefully skipped, transition to `TaskStatus.COMPLETED` with PR URL / hand-off message.

#### [MODIFY] [FeatureCommand.java](../../src/main/java/guru/thomasweber/devagent/cli/FeatureCommand.java), [WorkerCommand.java](../../src/main/java/guru/thomasweber/devagent/cli/WorkerCommand.java), & [DetachedWorkerLauncher.java](../../src/main/java/guru/thomasweber/devagent/workspace/DetachedWorkerLauncher.java)
- Pass `offline` and `out` into `WorktreeTaskExecutor.ExecutionRequest`.
- Add `@Option(names = {"--offline"})` to `WorkerCommand` and propagate `--offline` in `DetachedWorkerLauncher` when `offline` is `true` (preserving existing `launchWorker` / `buildWorkerCommand` signatures as overloads).

#### [MODIFY] [AgentArchitectureTest.java](../../src/test/java/guru/thomasweber/devagent/AgentArchitectureTest.java)
- Extend `statusAndLogsCommandsMustNotAccessPersistenceOrJpa` (or add a companion rule) ensuring read-only telemetry commands (`StatusCommand`, `LogsCommand`, `MetricsCommand`) do not depend on `..remote..` either.
- Verify `recordsAndEntitiesMustRegisterReflection` (`..remote..` and `..model..`), `toolsMustBeApplicationScoped` (`CodeWorkspaceTools`), and `recordsWithFourOrMoreFieldsMustProvideBuilder` all pass.

---

### Component 6: Canonical Test Fixtures, TDD Suites & Documentation Synchronization

#### [NEW] Test Mothers (`src/test/java/guru/thomasweber/devagent/testutil/`)
- `PullRequestRefMother.java` + `PullRequestRefMotherTest.java`
- `ReviewThreadMother.java` + `ReviewThreadMotherTest.java`
- `SonarIssueMother.java` + `SonarIssueMotherTest.java`

#### [NEW] L1 Unit Tests (`*Test.java`, 1-to-1 per production class)
- `GitHubCoordinateTest`, `PullRequestRefTest`, `CiCheckRunTest`, `SonarIssueTest`, `SonarQualityGateResultTest`, `ReviewCommentTest`, `ReviewThreadTest`, `ReviewTriageDecisionTest`, `RemoteDeliveryOutcomeTest`, `DeliveryDurationTest`
- `GitHubDtosTest`, `SonarCloudDtosTest`, `RemoteClientFactoryTest`, `GitHubRemoteResolverTest`, `RemoteLogSanitizerTest`
- `CodeWorkspaceToolsTest` (including traversal escapes, `.git/**` protection, and symlink rejection), `RemediationChatModelSupplierTest`
- `DraftPullRequestServiceTest`, `RemoteCiHealingServiceTest`, `SonarCloudRemediationServiceTest`, `CodeRabbitTriageServiceTest`, `RemoteDeliveryOrchestratorTest`
- Updates to `DevAgentConfigLoaderTest`, `GitWorktreeServiceTest`, `WorktreeTaskExecutorTest`, `FeatureCommandTest`, `WorkerCommandTest`, `DetachedWorkerLauncherTest`

#### [NEW] L2 & L3 Integration Tests (`*IT.java`)
- `RemoteDeliveryPipelineIT.java`: `@QuarkusTest` using an embedded JDK `HttpServer` stubbing GitHub REST, GitHub GraphQL, and SonarCloud REST endpoints plus a real `@TempDir` bare Git `origin` remote and worktree. Verifies:
  1. Branch push + Draft PR creation + label assignment
  2. Failing CI check-run log download (including `302` redirect without leaking `Authorization` header) -> remediation patch -> local Maven compile -> commit & push -> CI pass
  3. SonarCloud `ERROR` -> `/api/issues/search` -> `fix(sonar): resolve <rule-id>` commit & push -> `OK`
  4. GraphQL `markPullRequestReadyForReview` promotion
  5. CodeRabbit 3-way triage (`ACCEPT_AND_FIX`, `REBUT_WITH_ADR`, `DISMISS`, `DEFER_TO_HUMAN` on human reply & bot ping-pong cap) and GraphQL `resolveReviewThread`
  6. Merge endpoint is **never** called
- Update [NativeDevAgentIT.java](../../src/test/java/guru/thomasweber/devagent/cli/NativeDevAgentIT.java) (if needed) to verify native AOT reflection on remote/model types and $<50\text{ ms}$ cold boot SLA.

#### [MODIFY] Repository Documentation & Agent Harness
- Update [ARCHITECTURE.md](../../ARCHITECTURE.md) (mark Cycle 5 `DONE` upon completion, document `api-base-url` / `host-url` config options, update Section 8 implementation details).
- Update [PROJECT_CONTEXT.md](../../PROJECT_CONTEXT.md), [README.md](../../README.md), [AGENTS.md](../../AGENTS.md), [05-testing-standards.md](../../.agents/rules/05-testing-standards.md), and `.agents/skills/` (`backend-engineer`, `langchain4j-specialist`, `sonar-remediation`, `test-engineer`, `test-manager`) to register the new Cycle 5 classes and test mothers.

---

## Verification Plan

### Automated Tests
Execute strictly following the Spotless-First and TDD quality gate protocol:
1. **Auto-Format Code:**
   ```bash
   ./mvnw spotless:apply
   ```
2. **Compile, ArchUnit & Fast Unit Tests ($< 15\text{ s}$):**
   ```bash
   ./mvnw test -Dtest=*Test
   ```
3. **Architecture & Sandbox Verification:**
   ```bash
   ./mvnw test -Dtest=AgentArchitectureTest,WorkspaceJailValidatorTest
   ```
4. **JaCoCo Quality Gates (Line $\ge 95.0\%$, Condition/Branch $\ge 90.0\%$):**
   ```bash
   ./scripts/parse_jacoco.py --threshold 95.0 --fail-under-gates
   ```
5. **Import Hygiene & Markdown Link Verification:**
   ```bash
   python3 scripts/verify_import_hygiene.py
   python3 scripts/verify_markdown_links.py
   python3 -m unittest discover -s tests/scripts
   ```
6. **Full Clean Build & Integration Verification (`*IT.java`):**
   ```bash
   ./mvnw clean verify
   ```
7. **Native Mandrel Verification (L3 Cold Boot $< 50\text{ ms}$):**
   ```bash
   ./mvnw verify -Pnative
   ```

### Manual Verification
1. Configure a test GitHub repository with GitHub Actions, SonarCloud, and CodeRabbit enabled, export `GITHUB_TOKEN` (and `SONAR_TOKEN` if SonarCloud is enabled), and run `dev-agent feature "Add health check endpoint"` inside the repository.
2. Verify `dev-agent status` reports `CI_POLLING` heartbeats without H2 lock collisions while `dev-agent` pushes the `feature/<task-id>-...` branch, opens a Draft PR, self-heals any CI/Sonar findings, promotes the PR to Ready for Review, and triages CodeRabbit threads.
3. Confirm a human reply on any CodeRabbit thread immediately triggers `DEFER_TO_HUMAN` without automated replies, and verify the PR is **never** automatically merged.
4. Run `dev-agent feature --offline "Local change"` in a repo with a remote and confirm remote push/PR creation is cleanly skipped.
