---
name: devops-engineer
description: Manages GraalVM Mandrel native compilation, GitHub Actions CI pipelines, multi-platform releases, and CLI installation packaging for dev-agent.
---

# DevOps & Release Engineering Skill (`devops-engineer`)

This skill governs native compilation, CI automation, artifact packaging, and installation scripting for **dev-agent**. All test lifecycle and quality gate enforcement must adhere to [05-testing-standards.md](../../rules/05-testing-standards.md) and [03-quality-and-slas.md](../../rules/03-quality-and-slas.md).

---

## 1. GraalVM Native Compilation

* **Build Command:**  
  `./mvnw clean package -Dnative -Dquarkus.native.container-build=true`
* **Performance Target:**  
  Binary size $<60\text{ MB}$, cold boot $<50\text{ ms}$, idle memory $<40\text{ MB}$.
* **Level 3 Native Verification:**  
  Verify native binary cold start and subcommand execution via `@QuarkusMainIntegrationTest` (`NativeDevAgentIT`) in the `native` Maven profile (`-Dnative.enforce-cold-start-sla=false` in CI until Cycle 6 lazy datasource hardening unlocks strict `<50 ms` CI enforcement).
* **Tier-1 Platforms & Global Install:**  
  Target `Linux`, `macOS`, and `WSL2` (`WSL_DISTRO_NAME` PowerShell toast bridge) across Cycles 5–9; defer native Windows Win32 packaging and `windows-latest` Mandrel CI to the Future Backlog.
* **Global Installation Path:**  
  Installs binary to `~/.local/bin/dev-agent`.

---

## 2. GitHub Actions CI Pipeline

* Workflows live under [`.github/workflows/ci.yml`](../../../.github/workflows/ci.yml) and [`.github/workflows/cache-warmup.yml`](../../../.github/workflows/cache-warmup.yml).
* Runs on `ubuntu-latest` with Java 25 LTS (Temurin) via `actions/setup-java@v6` without implicit `cache: 'maven'` (which skips saving on job failure and lacks `restore-keys`).
* Uses explicit two-phase caching (`actions/cache/restore@v6` + `actions/cache/save@v6` guarded by `if: ${{ !cancelled() && steps.*.outputs.cache-hit != 'true' }}`) with `maven-${{ runner.os }}-${{ hashFiles('**/pom.xml', '.mvn/wrapper/maven-wrapper.properties') }}` (`restore-keys: maven-${{ runner.os }}-`) and `sonar-${{ runner.os }}-${{ hashFiles('**/pom.xml') }}` (`restore-keys: sonar-${{ runner.os }}-`), pruning `guru/thomasweber` and `*.lastUpdated` before saving.
* `cache-warmup.yml` runs on a 4-day schedule (`0 3 */4 * *`) and `workflow_dispatch` on `main` to keep baseline caches inside GitHub's 7-day retention window.
* Steps in `ci.yml`:
  1. Checkout with full history (`actions/checkout@v7`).
  2. Setup JDK 25 + restore Maven & Sonar caches.
  3. Validate code formatting: `./mvnw --batch-mode spotless:check`.
  4. Run Python automation unit tests: `python3 -m unittest discover -s tests/scripts`.
  5. Verify Markdown links and import hygiene.
  6. Build and verify: `./mvnw --batch-mode clean verify`.
  7. Enforce coverage quality gates: `./scripts/parse_jacoco.py --threshold 95.0 --fail-under-gates`.
  8. Run SonarCloud analysis, persist caches on `!cancelled()`, and upload JaCoCo artifact.

---

## 3. Two-Phase Test Execution & JaCoCo Isolation

To guarantee honest test coverage metrics and prevent the "happy-path coverage illusion":
* **L1 Unit Tests (`*Test.java` via Surefire):**
  - Execute fast POJO tests without container overhead ($<3\text{ s}$).
  - Standard `jacoco-maven-plugin:prepare-agent` instruments unit test bytecode and exports coverage to `target/site/jacoco/jacoco.xml`.
  - SonarCloud Quality Gate strictly consumes this pure unit test report.
* **L2 Integration Tests (`*IT.java` via Failsafe):**
  - Execute container-dependent tests (`@QuarkusTest`) during `integration-test` / `verify` phases.
  - Failsafe explicitly disables Quarkus JaCoCo via `<quarkus.jacoco.enabled>false</quarkus.jacoco.enabled>` to prevent bytecode conflicts, coverage inflation, and 10-second agent shutdown timeouts.

---

## 4. Standard Tool Chaining & Script Lifecycle Governance

* **Standard CI Tool Chaining:** Use standard `gh` and `jq` commands to inspect pull requests and workflow runs rather than writing ad-hoc scripts:
  - Check PR checks: `gh pr checks <PR>`
  - Get latest run status: `gh run list --branch <BRANCH> --json databaseId,status,conclusion --jq '.[0]'`
  - Stream workflow run progress: `gh run watch <RUN_ID>`
* **Prohibition of Ad-Hoc Scripts:** Ad-hoc inline Python commands (`python3 -c "..."`) or scratch files are strictly prohibited.
* **Script Lifecycle Requirement:** Any script added to `scripts/` MUST have unit tests under `tests/scripts/` (executed via `python3 -m unittest discover -s tests/scripts`) and be documented in `AGENTS.md` (Section 2).
