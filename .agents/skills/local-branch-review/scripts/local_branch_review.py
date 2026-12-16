"""Sequential lead-architect and test-manager branch review workflow for run_workflow."""

import subprocess


def resolve_branch() -> str:
    branch = args.get("branch") if "args" in globals() and isinstance(args, dict) else None
    if branch:
        return branch
    return subprocess.check_output(
        ["git", "branch", "--show-current"],
        text=True,
    ).strip()


def resolve_base() -> str:
    if "args" in globals() and isinstance(args, dict):
        return args.get("base") or "main"
    return "main"


def build_architect_prompt(branch: str, base: str) -> str:
    return f"""First, read `.agents/skills/lead-architect/SKILL.md` and follow its guidance.
Also read `.agents/templates/local-branch-review-template.md` and `AGENTS.md`.
Use project-relative paths for tool invocations and references whenever possible.

Your task is Step 1 (Architecture & Design Audit) of the local branch review for the current branch (`{branch}`) against base branch `{base}`.
IMPORTANT: Do NOT modify any production or test source files. Only create/write `review.md` in the repository root.

Audit scope & process:
1. Inspect the branch changes against `{base}` (`git log {base}..HEAD --stat`, `git diff {base}...HEAD`, and `git status`).
2. Check relevant architecture docs, implementation plans, ADRs under `docs/adr/`, `SERVICE.md` (if present), `.agents/rules/`, and architectural fitness rules (`AgentArchitectureTest`).
3. Review all changes in the current branch against the implementation plan, ADRs, `AGENTS.md`, `SERVICE.md`, `.agents/rules/02-coding-standards.md`, and architectural fitness rules (`AgentArchitectureTest` + NullAway already check package `@NullMarked`, `Optional<T>` fields/params, and non-private `@Nullable` returns). Focus on implementation gaps, security mistakes, SOLID violations, and judgment-based nullability hygiene—specifically flagging redundant `Objects.requireNonNull*`/`isNull`/`nonNull` checks on non-nullable `@NullMarked` parameters, records, or CDI collaborators, compact-constructor `null` coalescing where `<Record>Builder` defaults belong, and unjustified `@Nullable` parameters on non-private APIs outside genuine external boundaries (JDK `@Nullable`, `*Dtos`, `@Entity`/Panache, LangChain4j AI/Tool, Picocli, security jail, or `private @Nullable` state). Verify line numbers and file paths directly from the files you read.
4. Initialize `review.md` in the repository root from `.agents/templates/local-branch-review-template.md`:
   - Set `- **Branch:** {branch}`
   - Set `- **Base:** {base}`
   - Set `- **Architect Review:** Complete`
   - Set `- **Test Review:** Pending`
   - Fill in `## 1. Architecture & Design Findings (\\`lead-architect\\`)` using sequential `[ARCH-001]`, `[ARCH-002]`, etc. (replacing the template example block, or writing `No findings.` if there are none). Each finding must include Severity (`Blocker` | `Major` | `Minor`), Category (`Architecture / ADR` | `Security` | `Implementation Gap` | `SOLID / Clean Code`), exact Location (`path/to/file.ext:start-end`), Reference, Finding, Required Fix, and Acceptance Criteria.
   - Update `## Summary & Merge Readiness` (`Verdict`, `Counts`, `Key Risks`) to reflect Section 1 findings.
   - Leave Section 2 (`## 2. Test & Verification Findings (\\`test-manager\\`)`) and Section 3 (`## 3. Remediation Sequencing Notes`) intact from the template for Step 2.

When `review.md` is written, call `finish` with a concise summary of your architecture review findings and counts.
"""


def build_test_manager_prompt(branch: str, base: str) -> str:
    return f"""First, read `.agents/skills/test-manager/SKILL.md` and follow its guidance.
Also read `.agents/rules/05-testing-standards.md` and `review.md`.
Use project-relative paths for tool invocations and references whenever possible.

Your task is Step 2 (Test & Verification Audit) of the local branch review for the current branch (`{branch}`) against base branch `{base}`.
IMPORTANT: Do NOT modify any production or test source files. Only update `review.md` in the repository root. Preserve Section 1 (`## 1. Architecture & Design Findings`) completely unchanged!

Audit scope & process:
1. Inspect all new and modified branch tests and production changes (`git diff {base}...HEAD --stat`, `git diff {base}...HEAD`) as well as any `ARCH-NNN` findings recorded in Section 1 of `review.md`.
2. Audit branch tests and test coverage (including coverage for any `ARCH-NNN` findings) for blind spots, missed edge cases, shallow assertions, test isolation/flakiness, and compliance with `.agents/rules/05-testing-standards.md` and `AGENTS.md` (e.g., no `@Transactional` on tests, builder/Mother usage for 4+ field records, no `null` arguments or `.thenReturn(null)` stubs on `@NullMarked` non-null collaborators outside explicit external-boundary tests, no reflection hacks, JaCoCo gate awareness, ArchUnit/IT coverage).
3. Update `review.md` in the repository root:
   - Keep `Architect Review: Complete` and Section 1 (`## 1. Architecture & Design Findings`) completely unchanged.
   - Set `- **Test Review:** Complete`.
   - Populate `## 2. Test & Verification Findings (\\`test-manager\\`)` using sequential `[TEST-001]`, `[TEST-002]`, etc. (replacing the template example block, or writing `No findings.` if there are none). Link any related architecture finding via `Related Finding: ARCH-NNN` (or `None`). Include Severity (`Blocker` | `Major` | `Minor`), Category (`Blind Spot` | `Missed Edge Case` | `Shallow Assertion` | `Test Isolation / Flakiness`), exact Location (`path/to/TestFile.ext:start-end`), Related Finding, Finding, Required Fix, and Acceptance Criteria.
   - Record any dependency/ordering constraints in `## 3. Remediation Sequencing Notes`.
   - Recalculate `## Summary & Merge Readiness` (`Verdict`, `Counts` summing all Section 1 + Section 2 findings by Blocker/Major/Minor, and `Key Risks`). Set `Verdict` to `Blocked` if any Blocker exists, `Needs Remediation` if Major/Minor findings exist with 0 Blockers, or `Ready` if total findings equal 0.

When `review.md` is updated, call `finish` with a concise summary of your test review findings and the updated totals.
"""


BRANCH = resolve_branch()
BASE = resolve_base()


async def run_step(step_name: str) -> str:
    if step_name == "architect":
        phase("Step 1: Architecture & Design Audit (lead-architect)")
        log(f"Starting lead-architect review for {BRANCH} against {BASE}...")
        res = await agent(
            prompt=build_architect_prompt(BRANCH, BASE),
            schema={"type": "string"},
            role="Lead Architect Review",
            type_name="self",
            workspace="inherit",
        )
        log(f"Architect review finished: {res}")
        return res
    if step_name == "test_manager":
        phase("Step 2: Test & Verification Audit (test-manager)")
        log(f"Starting test-manager review for {BRANCH} against {BASE}...")
        res = await agent(
            prompt=build_test_manager_prompt(BRANCH, BASE),
            schema={"type": "string"},
            role="Test Manager Review",
            type_name="self",
            workspace="inherit",
        )
        log(f"Test review finished: {res}")
        return res
    raise ValueError(f"Unknown workflow step: {step_name}")


results = await pipeline(["architect", "test_manager"], run_step)
print(f"Sequential review pipeline complete for {BRANCH} (base: {BASE}).")
for idx, result in enumerate(results, 1):
    print(f"Step {idx}: {result}")
