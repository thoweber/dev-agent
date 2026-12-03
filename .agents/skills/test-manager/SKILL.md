---
name: test-manager
description: Governs test strategy, L1 unit, L2 integration, and L3 native CLI test planning, and TDD protocol enforcement for dev-agent.
---

# Test Manager & Quality Strategy Skill (`test-manager`)

This skill governs test tiering, testing pyramid compliance, and Test-Driven Development (TDD) execution strategy across **dev-agent**. Consult [05-testing-standards.md](../../rules/05-testing-standards.md) for full project test architecture and engineering invariants.

---

## 1. Testing Pyramid & Tiering

* **Level 1 (Unit & In-Memory):** Target fast unit tests ($<10\text{ s}$) using AssertJ and Mockito. Inner loop feedback for CLI commands, validators, and SPIs.
* **Level 2 (Integration & ArchUnit):** Architecture verification via `AgentArchitectureTest`, filesystem sandbox tests via `WorkspaceJailValidatorTest`, real Git worktree isolation via `GitWorktreeIntegrationIT`, detached CLI telemetry via `DetachedWorkerIT`, and in-memory H2 repository tests.
* **Level 3 (Native Executable & CLI Sub-Process):** Verifies the compiled GraalVM native binary (`~/.local/bin/dev-agent`) against test projects. SLA: $<50\text{ ms}$ cold start.

---

## 2. Mandatory TDD Verification

* Never commit production code without a pre-existing failing test (`RED`).
* Derive assertions strictly from specifications/ADRs first—never mirror buggy implementation behavior into tests.
* For multi-stage orchestrators, verify milestone sequence via `Mockito.inOrder(...)` and test every boolean toggle (`true`/`false`) + escalation combination (`humanInterventionRequired`, `deliverySucceeded`, `promotedReady`).
* Ensure code reaches `GREEN` with minimal viable changes.
* Complete `REFACTOR` with `./mvnw spotless:apply` and coverage checks.

---

## 3. Test Governance Invariants

* **Quality Gates:** Line Coverage $\ge 95.0\%$, Condition/Branch Coverage $\ge 90.0\%$, verified via `./scripts/parse_jacoco.py --fail-under-gates`.
* **Zero-Reflection & Anti-Synthetic-Seams Policy:** Tests must verify observable behavior through public contracts; reflective tampering (`field.setAccessible(true)`), weakening private encapsulation, or creating artificial seams is strictly prohibited.
* **Canonical Fixtures:** Shared test factories (`TaskRunMother`, `StepAuditMother`, `WorktreeStateMother`, `WorktreeTestFixture`) must be used for complex records instead of duplicate inline builder setups.
* **Script Verification Parity:** Python guardrail scripts must have automated unit tests under `tests/scripts/`.
