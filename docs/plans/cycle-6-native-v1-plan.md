# Cycle 6 Implementation Plan: Native Hardening, Operational Hygiene & Quarkus v1.0

> **Status:** **DONE** — Completed Cycle 6 deliverables targeting `dev-agent` v1.0.

---

## Goal Description

Harden `dev-agent` into a sub-50 ms GraalVM/Mandrel native executable (`~/.local/bin/dev-agent`) across Tier-1 platforms (`Linux`, `macOS`, and `WSL2` with Windows PowerShell toast notifications via `WSL_DISTRO_NAME`), adding hard financial circuit breakers, H2 MVStore LOB compression/compaction, and operational self-diagnostics (`dev-agent doctor [--fix]`).

---

## Proposed Deliverables

1. **Sub-50 ms Mandrel AOT Native Binary (`pom.xml`, `native/`, `cli/`):**
   - Suppress eager Hibernate ORM / Agroal / H2 `AUTO_SERVER` initialization on fast read-only/diagnostic subcommands (`status`, `logs`, `metrics`, `doctor` fast path) so native CLI invocations satisfy the $<50\text{ ms}$ default cold-boot SLA (`native.cold-start-sla-ms=50` in `pom.xml`; shared GitHub Actions `ubuntu-latest` CI overrides `-Dnative.cold-start-sla-ms=75` with p90 of 10 probes in `.github/workflows/ci.yml` due to hypervisor jitter).
   - Bundle `harness-templates/**` inside native resources (`resources-config` / Quarkus native includes).
   - Enforce `@RegisterForReflection` across all entities, DTOs, typed UI events (`ADR-016`), and `@Tool` beans via `AgentArchitectureTest`.
   - Package global installer script/target for `~/.local/bin/dev-agent` across Linux, macOS, and WSL2.
2. **Economic Hard Ceilings (`budget/`, `cognitive/`, `workspace/`):**
   - Enforce per-task dollar (`max-task-cost-usd: 2.00`) and token (`max-task-tokens: 250000`) hard stops across Planner, Coder, Gatekeeper, Remediation, and Retrospective phases.
   - When exceeded, immediately halt loops, roll back uncommitted worktree changes via `GitWorktreeService.resetToBase`, emit terminal heartbeat/notification, and exit cleanly.
3. **H2 MVStore Tuning & `StepAuditPayloadEntity` LOB Compression (`application.properties`, `entity/`):**
   - Retain strict single-file ACID storage in `~/.config/dev-agent/data/agent.mv.db` (`RETENTION_TIME=0`, `MAX_LENGTH_INPLACE_LOB=4096`, `MAX_COMPACT_TIME=50`).
   - Introduce compressed payload storage (`StepAuditPayloadEntity` with GZIP compression) and on-demand compaction/defragmentation invoked via `dev-agent doctor --fix` (with `WARN` status reported by `dev-agent doctor` when `agent.mv.db` exceeds `100 MB`).
4. **Operational Self-Check Command (`dev-agent doctor [--fix]`):**
   - Audit host toolchain readiness (`git`, `java`, `./mvnw`, optional `bwrap` sandbox).
   - Detect and prune orphaned worktrees under `.git/dev-agent-worktrees/` with `--fix`.
   - Run batch payload tombstoning (`> 7` days old) followed by `SHUTDOWN COMPACT`.
5. **v1.0 Scope Boundary:**
   - Frontend Subsystem (`NpmBuildSystem`, `AngularFrameworkConvention`, `ADR-007`), offline Ollama failover (`--offline`), Vert.x Web Review UI (`:9999`, `ADR-010`), and Windows native CI stay in the **Future Backlog**.

---

## Verification Plan
- **L3 Native Verification (`./mvnw verify -Dnative`):** Strict `<50 ms` default `NativeDevAgentIT` SLA enforced locally (`native.cold-start-sla-ms=50`); CI Docker Mandrel verification enforces `p90 <= 75 ms` via `-Dnative.cold-start-sla-ms=75` on shared `ubuntu-latest` runners.
- **Database & Doctor Integration Tests:** `*IT` tests for `StepAuditPayloadEntity` LOB round-trip compression, `SHUTDOWN COMPACT` safety, and `dev-agent doctor --fix` orphaned worktree pruning.
- **Budget Circuit Breaker Tests:** Deterministic unit & integration tests verifying rollback + non-destructive termination when cumulative cost exceeds `$2.00` or token threshold exceeds `250k`.
