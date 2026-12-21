# Workflow: Autonomous SonarCloud & CodeRabbit Remediation Loop

This workflow defines the standardized 6-step loop for autonomous agents to ingest, triage, patch, and verify SonarCloud Quality Gate issues and CodeRabbit AI review comments.

---

## Step 1: Quality Gate & Issue Ingestion

Execute the following commands to inspect remote quality gate status and active findings:

1. **Query and audit SonarCloud Quality Gate status, open issues, and security hotspots:**  
   `check_sonarcloud.py` fetches Quality Gate results, open issues, and unreviewed security hotspots for the repository, active Pull Request, or target branch from the SonarCloud Web API.  
```bash
  ./scripts/check_sonarcloud.py
  ./scripts/check_sonarcloud.py --check-status
  ./scripts/check_sonarcloud.py --issues
  ./scripts/check_sonarcloud.py --hotspots
  ./scripts/check_sonarcloud.py --details
  ./scripts/check_sonarcloud.py --pr 8
  ./scripts/check_sonarcloud.py --branch main
  ./scripts/check_sonarcloud.py --json
  ./scripts/check_sonarcloud.py --fail-on-error
  ./scripts/check_sonarcloud.py --uncovered
```

3. **GitHub PR Review Threads & CodeRabbit Audit:**
   ```bash
   ./scripts/check_pr_reviews.py
   ./scripts/check_pr_reviews.py --details
   ```
4. **GitHub PR Review Progress Status:**
   ```bash
   ./scripts/check_pr_reviews.py --check-status
   ```

---

## Step 2: Review Comment Classification & Multi-Agent Safety Guardrails

### Autonomous Safety Invariants
* **Human-Override Precedence**: Human developer instructions and review comments take absolute precedence over bot feedback. If a bot recommendation conflicts with a human requirement or architectural guideline, always adhere to the human requirement.
* **Bot-Turn Detection & Loop Breaker**: Limit automated responses to 1 reply per comment thread. Never enter iterative bot-to-bot conversational ping-pong loops.

### 3-Way Comment Classification
Triage every CodeRabbit comment into one of three action states:

1. **`ACCEPT_AND_FIX`**:
   * Valid bugs, missed edge cases, security vulnerabilities, or documentation bugs.
   * Action: Apply minimal precision code patch via TDD, run local tests, commit, push, and resolve thread.
2. **`REBUT_WITH_ADR`**:
   * The reviewer suggests a pattern explicitly forbidden by project ADRs (e.g. raw directory symlinks, blocking Vert.x event loops, or slow Testcontainers in micro-TDD).
   * The comment flags stubbed code that is explicitly scheduled for future evolutionary cycles in `ARCHITECTURE.md`.
   * Action: Post an architectural rebuttal citing the specific ADR or Roadmap Phase and resolve thread.
3. **`DISMISS`**:
   * Hallucinations, subjective formatting preferences, or invalid recommendations.
   * Action: Post an explanation and dismiss the finding.

---

## Step 3: Targeted TDD Remediation Loop

1. **Spotless-First Rule**: Whenever adding or modifying code, run `./mvnw spotless:apply` before any other Maven goals (such as `./mvnw test`) to prevent formatting failures.
2. **Duplication Reduction First**: Replace repetitive tests with `@ParameterizedTest` (`java:S5976`) to keep line duplication $<3\%$.
3. **Coverage Enforcement**: Add 1-to-1 boundary tests for uncovered branches and accessors until JaCoCo line coverage reaches $\ge 95\%$ and condition/branch coverage reaches $\ge 90\%$.
4. **Terminal Output Sanitization**: Route CLI output through `spec.commandLine().getOut()` and annotate CLI classes with `@SuppressWarnings("java:S106")`.

---

## Step 4: Local Verification Gate

Before pushing any commit, verify that all local checks pass in accordance with `AGENTS.md` Rule 2:

```bash
# 1. Auto-Format Code (Always Run First):
./mvnw spotless:apply

# 2. Fast Unit Tests (< 10s):
./mvnw test -Dtest=*Test

# 3. ArchUnit Native Compliance & Path Jail Verification (< 15s):
./mvnw test -Dtest=AgentArchitectureTest,WorkspaceJailValidatorTest

# 4. JaCoCo Coverage Audit (Line >= 95%, Condition >= 90%) (< 2s):
./scripts/parse_jacoco.py --threshold 95.0 --fail-under-gates

# 5. Full Clean Build & Verification (< 30s):
./mvnw clean verify
```

---

## Step 5: Remote Delivery, Quality Gate Polling & Review Completion Detection

1. Stage and commit with conventional messages: `fix(cli): ...`, `test(cli): ...`, `docs(adr): ...`.
2. Push to the active feature branch:
   ```bash
   git push origin feature/<TASK-ID>-<slug>
   ```
3. Reply to existing CodeRabbit comments on GitHub and resolve threads:
   ```bash
   ./scripts/check_pr_reviews.py --thread <THREAD_ID> --reply "Resolved. <explanation>" --resolve
   ```
4. Bounded SonarCloud Quality Gate polling:
   ```bash
   # Poll SonarCloud with max 5 attempts (30s sleep) and fail-fast error detection:
   for i in {1..5}; do
     sleep 30
     STATUS=$(curl -s "https://sonarcloud.io/api/qualitygates/project_status?projectKey=thoweber_dev-agent&pullRequest=<PR_ID>" | jq -r '.projectStatus.status')
     echo "SonarCloud status (attempt $i/5): $STATUS"
     if [ "$STATUS" = "OK" ]; then
       echo "Quality Gate PASSED!"
       break
     elif [ "$STATUS" = "ERROR" ] || [ "$STATUS" = "WARN" ]; then
       echo "Quality Gate FAILED with status: $STATUS"
       exit 1
     fi
   done
   if [ "$STATUS" != "OK" ]; then
     echo "Quality Gate FAILED: status did not reach OK after 5 attempts (last status: $STATUS)"
     exit 1
   fi
   ```
5. Bounded CodeRabbit Review Trigger & Completion Polling:
   First confirm whether a manual trigger is necessary (respecting CodeRabbit's **free-tier `< 100` changed files limit** and avoiding duplicate triggers that cancel active runs):
   * Wait ~30–60s after pushing so CodeRabbit has time to register a check run.
   * Run:
     ```bash
     ./scripts/check_pr_reviews.py --trigger-if-needed
     ```
     * If `changedFiles >= 100`, do **NOT** trigger `@coderabbitai review` — stop and advise the maintainer to split the PR or review incrementally.
     * If the latest CodeRabbit summary comment reports a **rate limit** (`rate limited by coderabbit.ai` / `Review limit reached`), do **NOT** re-trigger `@coderabbitai review` — report the reset window (e.g. `Next included review available in 39 minutes.`) and either wait until reset or hand off clearly noting that CodeRabbit is rate-limited. The script caches active cooldown windows per repository in `~/.cache/dev-agent/coderabbit-cooldown.json` (override via `CODERABBIT_COOLDOWN_CACHE_PATH`) so subsequent pushes that revert the sticky comment to `skip review` still back off until expiry or until a review completes.
     * If the CodeRabbit Check Run is `queued`, `in_progress`, or `completed` (`success`/`neutral`), do **NOT** trigger.
     * If no Check Run exists or `conclusion == "skipped"` (and not rate-limited), the script posts `@coderabbitai review` **at most once per `<HEAD_SHA>`**.

   To determine when CodeRabbit has finished its review (or hit a limit/skip), use one of the two canonical detection methods:

   **Method A: GitHub Check Runs API (Recommended)**  
   CodeRabbit registers a Check Run on `<HEAD_SHA>` with `name == "CodeRabbit"`.
   * **In-Progress**: `status: "queued"` or `"in_progress"`
   * **Completed**: `status: "completed"`, `conclusion: "success"` or `"neutral"` (or `"skipped"` if blocked by repository eligibility, rate limit, or `< 100` file limit — run `./scripts/check_pr_reviews.py --check-status` to distinguish `skipped` vs `rate_limited`)

   ```bash
   HEAD_SHA=$(git rev-parse HEAD)
   echo "Polling CodeRabbit check run on ${HEAD_SHA:0:7}..."
   for i in {1..10}; do
     RUN_JSON=$(gh api "repos/{owner}/{repo}/commits/${HEAD_SHA}/check-runs" \
       --jq '[.check_runs[] | select(.name == "CodeRabbit")][0]')
     STATUS=$(echo "$RUN_JSON" | jq -r '.status // empty')
     CONCLUSION=$(echo "$RUN_JSON" | jq -r '.conclusion // empty')

     echo "CodeRabbit check run (attempt $i/10): status=${STATUS:-missing}, conclusion=${CONCLUSION:-pending}"

     if [ "$STATUS" = "completed" ]; then
       echo "CodeRabbit review finished (conclusion=${CONCLUSION})!"
       break
     fi
     sleep 30
   done
   ```

   **Method B: Top-Level PR Comment Marker Inspection**  
   CodeRabbit maintains a top-level summary comment in `/issues/<PR_ID>/comments`.
   * **In-Progress**: The comment body contains `<!-- This is an auto-generated comment: review in progress by coderabbit.ai -->` and `Currently processing new changes in this PR`.
   * **Rate-Limited**: The comment body contains `<!-- This is an auto-generated comment: rate limited by coderabbit.ai -->` or `Review limit reached` (check `Next included review available in ...`). Stop retrying and report the cooldown window.
   * **Skipped**: The comment body contains `<!-- This is an auto-generated comment: skip review by coderabbit.ai -->` (e.g., automatic reviews disabled on repos with `< 10` stars).
   * **Completed**: The in-progress marker is removed and replaced with `<!-- recent_review_start -->` and the review summary.

   ```bash
   ./scripts/check_pr_reviews.py --check-status
   ```

6. Autonomous Loop Termination or Re-Ingestion:  
   Once CodeRabbit's review completes:
   * Query `gh api "repos/{owner}/{repo}/pulls/<PR_ID>/comments"` to inspect for any new review comments on the latest commit.
   * If new actionable comments exist, re-enter **Step 2 (Classification)**.
   * If no new actionable comments exist (or the recent review section notes *"No actionable comments were generated in the recent review"*), the remediation workflow terminates with **100% Quality Gate & Review Approval**.

---

## Step 6: Completion & Hand-Off (Strictly No Autonomous Merge)

* **Mandatory Merge Prohibition:** Under NO circumstances may the agent execute `gh pr merge`, run fast-forward merges into `main`, or use administrative bypasses (`--admin`). PR merging is exclusively reserved for the human user.
* **Hand-Off Protocol:**
  1. Confirm all CI checks are green (`gh pr checks`).
  2. Confirm SonarCloud Quality Gate passes (`status == "OK"`).
  3. Confirm JaCoCo quality gates pass (`./scripts/parse_jacoco.py --threshold 95.0 --fail-under-gates`).
  4. Confirm all inline and outside-diff CodeRabbit review findings are resolved (`./scripts/check_pr_reviews.py --details`).
  5. Present a concise markdown hand-off summary linking all modified files and test results, and invite the user to inspect and merge the pull request.
