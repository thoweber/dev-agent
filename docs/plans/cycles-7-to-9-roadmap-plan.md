# Cycles 7–9 & Future Backlog Architectural Roadmap Plan

> **Status:** **Planned (Cycles 7–9)** / **Backlog (Future)** — Sequences post-v1.0 capabilities after Cycle 6 ships.

---

## Cycle 7: Interactive JLine 3 TUI, Learning Telemetry & Rule Eval *(Planned)*

### 1. Project & Learning Telemetry (`dev-agent metrics [--learning]`)
- **Execution Efficiency View (`dev-agent metrics`):**
  - First-pass green rate (`internal_review_turns == 0 && remote_remediation_turns == 0`).
  - Mean/p95 inner-loop TDD retries and internal/remote remediation turns.
  - Median wall-clock latency and USD spend segmented by `cognitive_phase` (`PLANNING`, `GATEKEEPER`, `CODER`, `REMEDIATION`, `RETROSPECTIVE`).
  - **Rule Rot Detection:** Compares repeat incident rate before vs. after a learned rule transitions to `ACTIVE`.
- **Learning Weak-Area View (`dev-agent metrics --learning`):**
  - Clean-PR fast skip rate and isolated `RETROSPECTIVE` spend.
  - Internal vs. external catch rate (`ARCHITECT_GATE` vs. CI/Sonar/CodeRabbit/human overrides).
  - Failure Hotspot Matrix (`root_cause_category × trigger_source × affected_paths`), chronic-pain rules ranked by `AMENDED_EXISTING` count, and distillation signal-to-noise funnel (`NO_RULE`, `PROPOSED_NEW`, `AMENDED_EXISTING`, `ACTIVE`, `REJECTED`, plus review turnaround).

### 2. Hermetic Rule & Template Eval Harness (`dev-agent eval`)
- Portable `.agents/evals/<scenario-id>.yaml` scenario specifications (`base-commit`, `prompt`, `verify-command`, `expected-rules`).
- Replay inside isolated `.git/dev-agent-worktrees/eval-<id>/` worktrees with `execution_mode = 'EVAL'` stored in H2.
- `dev-agent eval --compare <baseline-id> <candidate-id>` reporting deltas across first-pass green rate, self-healing turns, latency, BM25 rule recall, and USD spend.

### 3. Interactive JLine 3 TUI Shell (`dev-agent` / `dev-agent chat`)
- Lazy-initialize `JLine 3` terminal raw mode strictly when starting interactive sessions, keeping one-shot commands under `<50 ms` ([ADR-016](../adr/ADR-016-typed-ui-events-and-lazy-tui.md)).
- Subscribe to Cycle 5B typed UI events (`TokenDeltaEvent`, `ToolStartedEvent`, `DiffApprovalEvent`, `DiagnosticEvent`, `CostUpdatedEvent`).
- Features: `Shift+Tab` mode cycling (**Plan**, **Interactive Approval**, **Auto-Accept**), inline colorized unified diffs with single-key `[y/a/n/e]` patch approvals, `/undo` turn snapshots backed by `GitWorktreeService`, `/` command & `@` fuzzy file autocomplete, and a sticky status footer (active branch/worktree, mode, session spend, rolling first-pass green rate).

---

## Cycle 8: Deterministic Quarkus Invariants & AST-Aware Java Editing *(Planned)*

1. **Bundled Quarkus Bytecode & CDI Invariant Gate:**
   - Ship a zero-config ArchUnit rule pack inside `harness-templates/` executing in `<2 s` against `target-agent/classes` before invoking LLM reviewers.
   - Deterministically catches CDI scope mismatches (`@RequestScoped` injected into `@ApplicationScoped`), blocking Panache calls on reactive Vert.x event loops without `@Blocking`, unannotated public REST endpoints, and missing `@RegisterForReflection` annotations at `$0.00` token spend.
2. **AST-Aware Java Structural Editing (`JavaParser`):**
   - Integrate pure-Java `JavaParser` (GraalVM native-safe, zero JNI) into `CodeWorkspaceTools` alongside `replaceInWorkspaceFile` (`patchFile`), exposing `addImport`, `addMethod`, `replaceMethod`, and `organizeImports` to eliminate syntax-level import and brace-offset errors.

---

## Cycle 9: Deep Security Gate, Targeted PITest & MCP Server Facade *(Planned)*

1. **Context-Triggered `SecurityEngineerAiService.auditDiff(...)`:**
   - Slot behind `UniversalArchitectGatekeeperAiService.evaluateDiff(...)` in the pre-push review hook (2-turn self-healing cap).
   - Triggered selectively when diffs touch REST endpoints, security annotations, or entity ID lookups; audits for BOLA/IDOR and missing `@RolesAllowed` checks, mandates HTTP `401`/`403`/`404` negative tests in the test diff, and automatically feeds `SECURITY_GATE:<CWE-ID>` findings into `conductPostMortem(...)`.
2. **Targeted PITest Mutation Gate:**
   - Invoke `org.pitest:pitest-maven:mutationCoverage` post-TDD scoped via `-DtargetClasses` and `-DtargetTests` on modified domain and security packages (zero mutations to the target repo's `pom.xml`), feeding surviving mutants back into targeted test remediation.
3. **Stdio MCP Server Facade (`dev-agent mcp-serve`):**
   - Expose worktree-isolated execution, BM25 rule search, and `target-agent/` test execution over stdio MCP so IntelliJ and external AI clients can delegate Quarkus tasks without primary workspace path drift.

---

## Future Backlog *(Deferred Until Quarkus/Java Engine Matures)*

- **Frontend Subsystem:** `NpmBuildSystem` (with encapsulated `frontend/node/npm` fallback), `AngularFrameworkConvention`, [ADR-007](../adr/ADR-007-contract-driven-sync.md) (`OpenAPI -> TypeScript` codegen), headless browser testing (`ChromeHeadless`), Storybook verification, and optional StrykerJS mutation gating.
- **Local Offline Failover:** `ModelRoutingService` fallback to local Ollama (`--offline`).
- **Embedded Web Review UI:** [ADR-010](../adr/ADR-010-embedded-vertx-review-gui.md) (`Vert.x` HTTP server on `:9999`, `--gui`).
- **Windows Native Graduation:** `windows-latest` Mandrel CI builds, NTFS file-lock handling, `mvnw.cmd` probing, and `@Tag("os-matrix")` cross-platform verification.
