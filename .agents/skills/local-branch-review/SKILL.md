---
name: local-branch-review
description: Run sequential lead-architect and test-manager branch reviews into review.md via run_workflow, verify review completeness, and generate a dependency-ordered remediation plan.
---

# Branch Internal Review & Remediation Planning

Execute this skill in strict sequence. Do not modify any production or test source files during this review. Use project-relative paths for tool invocations whenever possible (note: `run_workflow`'s `ScriptPath` parameter requires an absolute path resolved from `.agents/skills/local-branch-review/scripts/local_branch_review.py`).

## Stage 1: Sequential Skill Review via `run_workflow`

Invoke `run_workflow` using [local_branch_review.py](./scripts/local_branch_review.py) (`ScriptPath` pointing to that file in the workspace, optionally passing `Args={"branch": "<current-branch>", "base": "main"}`) to execute a strict 2-step sequential `pipeline()` (do not parallelize, because both subagents write to `review.md` in the repository root):

1. **Subagent Step 1 — Architecture & Design Audit (`lead-architect`):**
   - Activates [lead-architect](../lead-architect/SKILL.md).
   - Reviews all changes in the current branch against the implementation plan, ADRs, [AGENTS.md](../../../AGENTS.md), `SERVICE.md`, [02-coding-standards.md](../../rules/02-coding-standards.md), and architectural fitness rules. Focuses on implementation gaps, security mistakes, clean code/SOLID violations, and judgment-based nullability hygiene (unnecessary null checks inside `@NullMarked` code or unjustified non-private `@Nullable` parameters).
   - Initializes `review.md` in the repository root following the standard review structure (`Branch`, `Base`, `Architect Review`, `Test Review`, `Summary & Merge Readiness`, Sections 1–3), populates the metadata header (`Architect Review: Complete`, `Test Review: Pending`), fills in Section 1 using sequential `[ARCH-001]` IDs, updates `Summary & Merge Readiness`, and leaves Section 2 untouched.

2. **Subagent Step 2 — Test & Verification Audit (`test-manager`):**
   - Runs only after Subagent Step 1 finishes.
   - Activates [test-manager](../test-manager/SKILL.md).
   - Reads `review.md` in the repository root, preserves Section 1 completely unchanged, and audits all new and modified branch tests (plus test coverage for any `ARCH-NNN` findings) for blind spots, missed edge cases, shallow assertions, `@NullMarked` test/mock hygiene, and flakiness.
   - Populates Section 2 using sequential `[TEST-001]` IDs (linking related architecture issues via `Related Finding`), records ordering dependencies in Section 3 (`Remediation Sequencing Notes`), sets `Test Review: Complete`, and recalculates `Summary & Merge Readiness`.

## Stage 2: Pre-Flight Verification

Once `run_workflow` completes, read `review.md` in the main session before moving to remediation planning:

- Confirm that both `Architect Review` and `Test Review` are marked `Complete`. If either is still `Pending`, stop and report which step failed to complete.
- If `Verdict` is `Ready` and total findings equal zero, delete `review.md` and report that the branch passed internal review with no remediation required.

## Stage 3: Dependency-Ordered Remediation via `/plan`

If `review.md` contains one or more findings, present/run `/plan` in the main session using the following prompt (or produce the plan artifact directly if `/plan` is invoked by the user):

```text
/plan Read @review.md and produce a dependency-ordered remediation plan to resolve every ARCH-NNN and TEST-NNN finding without modifying any files yet.

Follow these planning rules strictly:

1. **Dependency-Ordered Grouping:** Organize all findings into sequential execution phases rather than flat severity lists:
   - **Phase 1 — Foundational Architecture, Security & Contract Fixes:** Group `Blocker` findings and any `ARCH-NNN` items that alter interfaces, module boundaries, schemas, or transactional/security invariants—including explicit ordering constraints listed in Section 3 (`Remediation Sequencing Notes`). Pair each `ARCH-NNN` item with any `TEST-NNN` finding that references it via `Related Finding` so regression tests are updated or added right alongside the structural fix.
   - **Phase 2 — Core Implementation & Clean-Code Remediations:** Group remaining `Major` and `Minor` `ARCH-NNN` items (implementation gaps, SOLID/clean-code violations) together with their linked `TEST-NNN` items, ordered so upstream callers or shared abstractions are updated before downstream consumers.
   - **Phase 3 — Standalone Test Hardening:** Group all remaining `TEST-NNN` findings (`Related Finding: None`) covering blind spots, missed edge cases, shallow assertions, and flakiness.

2. **Task Structure & Traceability:**
   - Every task must list the exact `[ARCH-NNN]` and/or `[TEST-NNN]` IDs it resolves and the target `Location` paths from @review.md.
   - End the plan with a **Finding Coverage Matrix** mapping every single `ARCH-NNN` and `TEST-NNN` ID from @review.md to its assigned task so zero findings are silently dropped.

3. **Mandatory Acceptance Criteria Gates:**
   - Embed the exact `Acceptance Criteria` from each finding as a required completion gate on its task.
   - Require running the specified test suite, ArchUnit rules, or build verification command at the end of each phase before starting the next phase.
   - Add a final verification step that runs the full branch test suite and deletes the temporary `review.md` file only after all acceptance criteria pass.
```
