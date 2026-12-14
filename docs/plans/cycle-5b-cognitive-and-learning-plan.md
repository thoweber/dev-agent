# Cycle 5B Implementation Plan: Cognitive Loop Wiring, Quick Wins & Learning Loop

> **Status:** **NEXT (Locked)** — Completes remaining Cycle 5 deliverables building on Phase 5A (`PR #12` Remote Quality Gates).

---

## Goal Description

Complete the second half of **Cycle 5** from the Master Roadmap while preserving strict compliance with [ADR-001](../adr/ADR-001-quarkus-picocli-native-cli.md)–[ADR-018](../adr/ADR-018-zero-binary-pre-commit-and-osv-gate.md):
1. Wire `FeatureCommand`, `WorkerCommand`, `PlanCommand`, and `WorktreeTaskExecutor` to a live multi-stage cognitive loop (`FullStackPlannerAiService`, `FullStackCodeSynthesizerAiService`, `UniversalArchitectGatekeeperAiService`).
2. Add inner-loop speed, static correctness, and zero-binary pre-commit security quick wins (`QuarkusConvention`, Error Prone compiler flags, secret/entropy scanner + `OSV.dev` dependency audit, and typed UI events per [ADR-016](../adr/ADR-016-typed-ui-events-and-lazy-tui.md)).
3. Implement the unified pre-push + post-push retrospective learning pipeline (`conductPostMortem`) with `.agents/lessons/` + `.agents/rules/learned/` outputs, anti-poisoning human review gates, `$0.00` clean-run fast skip, and `lesson_retrospectives` H2 storage ([ADR-017](../adr/ADR-017-unified-retrospective-learning-loop.md)).

```mermaid
flowchart TD
    CMD["FeatureCommand / WorkerCommand\n(WorktreeTaskExecutor)"] --> PLAN["FullStackPlannerAiService\n(Phased Implementation DAG)"]
    PLAN --> TDD["Inner TDD Loop\n(FullStackCodeSynthesizerAiService +\nQuarkusConvention + Error Prone)"]
    TDD --> SEC_PRE["Zero-Binary Pre-Commit Gate\n(Secret/Entropy + OSV.dev querybatch)"]
    SEC_PRE --> SNAP["Capture first_candidate_sha\n(git stash create)"]
    SNAP --> ARCH["UniversalArchitectGatekeeperAiService\n(evaluateDiff -> internal_review_turns)"]
    ARCH -->|"Rejected"| TDD
    ARCH -->|"Approved"| REMOTE["RemoteDeliveryOrchestrator\n(CI / Sonar / CodeRabbit ->\nremote_remediation_turns)"]
    REMOTE --> SKIP{"internal == 0 AND\nremote == 0?"}
    SKIP -->|"Yes (Clean PR)"| END_FREE["Skip conductPostMortem ($0.00)"]
    SKIP -->|"No"| POST["conductPostMortem (Temp 0.0)\n(.agents/lessons/ + .agents/rules/learned/ +\nlesson_retrospectives + RETROSPECTIVE cost)"]
```

---

## Proposed Architecture & Component Scope

### Component 1: Cognitive Loop Wiring & `QuarkusConvention` SPI (`cognitive/`, `spi/framework/`, `cli/`, `workspace/`)
- **`FullStackPlannerAiService`** (`cognitive/`): Generates structured implementation plans driven dynamically by `{rulesContext}` and `{retrievedAdrs}` (`PlanCommand` + `FeatureCommand`).
- **`FullStackCodeSynthesizerAiService`** (`cognitive/`): Executes Red-Green-Refactor inner TDD steps inside `WorktreeExecutionContext` using `CodeWorkspaceTools` and `BackendBuildTool` (with non-streaming/typed UI event emission).
- **`QuarkusConvention`** (`spi/framework/` implementing `BackendFrameworkConvention`):
  - Injects CDI scoping invariants (`@ApplicationScoped` vs `@RequestScoped`), `@Blocking` event-loop rules, and `@QuarkusTest`/`@InjectMock` guidance without hardcoding rules into cognitive interfaces.
  - Injects `-Dquarkus.devservices.enabled=false` + in-memory H2 settings during rapid micro-TDD loops.
  - Injects Google Error Prone compiler flags transparently during `target-agent/` `test-compile` executions.
- **Orchestrator & CLI Integration:** Wire `FeatureCommand`, `WorkerCommand`, `PlanCommand`, and `WorktreeTaskExecutor` through an explicit cohesive cognitive orchestrator bean (`ADR-015`) honoring `--yes`, detached worker mode, and clean termination.

### Component 2: Typed UI Events & Pre-Commit Secret/`OSV.dev` Gate (`model/`, `remote/`, `workspace/`)
- **Typed UI Events ([ADR-016](../adr/ADR-016-typed-ui-events-and-lazy-tui.md)):** Define `@RegisterForReflection` `@Builder(toBuilder = true)` event records in `model/`:
  - `TokenDeltaEvent`
  - `ToolStartedEvent`
  - `DiffApprovalEvent`
  - `DiagnosticEvent`
  - `CostUpdatedEvent`
  Emit events via a clean UI event sink/CDI event publisher so foreground CLI logs and Cycle 7's interactive `JLine 3` TUI share the same event stream.
- **Zero-Binary Pre-Commit Gate ([ADR-018](../adr/ADR-018-zero-binary-pre-commit-and-osv-gate.md)):**
  - Pure-Java regex + Shannon entropy scanner checking worktree diffs before commit.
  - `OsvVulnerabilityGateway` (inside `remote/` boundary package, validated by `RemoteEndpointValidator`, `@RegisterRestClient`) querying `https://api.osv.dev/v1/querybatch` whenever `pom.xml` changes in the diff (skipped cleanly under `--offline`).

### Component 3: Unified Retrospective Learning Pipeline (`cognitive/`, `entity/`, `model/`)
- **Candidate Checkpointing:** Capture `first_candidate_sha` via `git stash create` after local TDD and deterministic pre-commit checks succeed, immediately before internal AI gatekeeper review.
- **Turn & Trigger Attribution:** Track internal AI review rejections (`ARCHITECT_GATE`, ready for Cycle 9 `SECURITY_GATE:<CWE-ID>`) in `internal_review_turns`, and remote PR remediation turns (`REMOTE_CI`, `SONAR:<ruleKey>`, `CODERABBIT`, `HUMAN_OVERRIDE`) in `remote_remediation_turns`.
- **Clean-Run Fast Skip:** Skip `conductPostMortem(...)` at `$0.00` whenever `internal_review_turns == 0 && remote_remediation_turns == 0` (`first_candidate_sha.equals(final_commit_sha)`).
- **`UniversalArchitectGatekeeperAiService.conductPostMortem(...)` (`temperature: 0.0`):**
  - Input: `git diff <first_candidate_sha>..<final_commit_sha>` + structured remediation dossier.
  - Output: Raw post-mortems in `.agents/lessons/<task-id>.md` and deduplicated candidate rules in `.agents/rules/learned/<topic-slug>.md` with YAML frontmatter `status: proposed` (or `AMENDED_EXISTING` / `NO_RULE` to prevent BM25 dilution).
- **H2 Persistence Schema (`LessonRetrospectiveEntity` + `MetricLogEntity`):**
  ```sql
  CREATE TABLE lesson_retrospectives (
      id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
      project_id VARCHAR(128) NOT NULL,
      task_run_id BIGINT NOT NULL,
      task_id VARCHAR(128) NOT NULL,
      pr_number INT,
      first_candidate_sha VARCHAR(64) NOT NULL,
      initial_pr_sha VARCHAR(64) NOT NULL,
      final_commit_sha VARCHAR(64) NOT NULL,
      internal_review_turns INT NOT NULL DEFAULT 0,
      remote_remediation_turns INT NOT NULL DEFAULT 0,
      generalizable BOOLEAN NOT NULL,
      root_cause_category VARCHAR(64) NOT NULL,
      trigger_source VARCHAR(128),
      affected_paths VARCHAR(512),
      rule_outcome VARCHAR(32) NOT NULL, -- NO_RULE, PROPOSED_NEW, AMENDED_EXISTING, ACTIVE, REJECTED
      target_rule_slug VARCHAR(255),
      lesson_markdown_path VARCHAR(512),
      bm25_retrieval_count INT NOT NULL DEFAULT 0,
      created_at TIMESTAMP NOT NULL,
      reviewed_at TIMESTAMP,
      CONSTRAINT uk_lesson_project_task UNIQUE (project_id, task_id),
      CONSTRAINT fk_lesson_task_run FOREIGN KEY (task_run_id) REFERENCES task_runs(id) ON DELETE CASCADE
  );
  ```
  Extend `MetricLogEntity` with `cognitive_phase` tagging (including `'RETROSPECTIVE'`) to isolate learning spend cleanly (`ADR-012` + `ADR-017`).

---

## Verification Plan
- **Unit & ArchUnit (`./mvnw test -Dtest=*Test`):** 1-to-1 unit tests for `QuarkusConvention`, Error Prone compiler flag assembly, secret/entropy scanner, `OsvVulnerabilityGateway` (boundary DTO mapping per `ADR-014`), typed UI events, `conductPostMortem` `$0.00` clean-run skip logic, and updated `AgentArchitectureTest` rules (learned rule isolation + event publisher boundaries).
- **Integration Tests (`./mvnw clean verify`):** `LessonRetrospectiveEntity` companion `*IT` test (mandatory per JPA IT invariant), WireMock/HttpServer test for `OSV.dev` `/v1/querybatch`, and full cognitive -> pre-commit -> retrospective flow in isolated Git worktrees.
- **Quality Gates:** `./scripts/parse_jacoco.py --fail-under-gates` (`>= 95.0%` global line, `>= 90.0%` global branch, per-class `>= 85.0%`/`>= 80.0%` floors) + SonarCloud `OK` with `0` open issues.
