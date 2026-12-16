---
name: test-engineer
description: Authors 1-to-1 unit tests, ArchUnit native compliance rules, Picocli command tests, and boundary assertions using AssertJ for dev-agent.
---

# Test Engineer Skill (`test-engineer`)

This skill governs test engineering, ArchUnit architecture rule enforcement, Picocli CLI integration tests, and AssertJ test standards in **dev-agent**. Consult [05-testing-standards.md](../../rules/05-testing-standards.md) for full test architecture and engineering invariants.

---

## 1. 1-to-1 Test Mapping Standard

* Every production class MUST have its own dedicated 1-to-1 unit test class (`<TargetClassName>Test.java`).
* All `@Test` methods must use `@DisplayName("Given [precondition] - when [action/trigger] - then [expected outcome]")`.
* Use AssertJ (`assertThat()`, `assertThatThrownBy()`) exclusively. JUnit assertions are strictly forbidden.

---

## 2. ArchUnit Native Compliance Rules

All tests in `AgentArchitectureTest` verify native GraalVM safety and architecture invariants:
1. All methods annotated with `@Tool` must be declared in classes annotated with `@ApplicationScoped`.
2. All non-interface classes in packages `..model..`, `..entity..`, `..remote..`, and `..gui..` must be annotated with `@RegisterForReflection`.
3. Panache entities annotated with `@Entity` must only be accessed by classes in `guru.thomasweber.devagent.entity..`, AND every `@Entity` must be verified by a `*IT` JPA integration test in `guru.thomasweber.devagent.entity..` (`jpaEntitiesMustHaveIntegrationTests`).
4. Test methods (`@Test`, `@BeforeEach`, `@AfterEach`) must not be annotated with `@Transactional`.
5. `StatusCommand`, `LogsCommand`, and `MetricsCommand` must not depend on `..entity..`, `..remote..`, `jakarta.persistence..`, or `javax.sql..` (`statusAndLogsCommandsMustNotAccessPersistenceOrJpa`).
6. Production classes and `@QuarkusTest` `*IT` suites must inject `ObjectMapper` (`productionAndIntegrationClassesMustInjectObjectMapper`), and L1 unit tests must obtain mappers and socket/sync helpers from `JacksonTestFixture` (`unitTestsMustReuseJacksonTestFixture`).

---

## 3. Test Transaction Scope Protocol

* Never annotate `@Test` or lifecycle fixtures with `@Transactional`.
* Use `QuarkusTransaction.requiringNew().run(...)` or `.call(...)` for explicit transaction scoping in integration tests.
* Production service methods (`TaskPersistenceService`) manage their own transactional boundaries.

---

## 4. Coverage SLA & Quality Gates

* Repository overall code coverage MUST satisfy Line Coverage $\ge 95.0\%$ and Condition/Branch Coverage $\ge 90.0\%$, plus per-class floors (Line $\ge 85.0\%$ for $\ge 25$ lines, Condition/Branch $\ge 80.0\%$ for $\ge 5$ branches on non-`*Entity` classes), verified via `./scripts/parse_jacoco.py --fail-under-gates`. Consult [03-quality-and-slas.md](../../rules/03-quality-and-slas.md).
* Test engineers MUST analyze local JaCoCo reports (`target/site/jacoco/jacoco.csv` / `jacoco.xml`) using `scripts/parse_jacoco.py`:
  - Inspect changed branch classes + uncovered lines: `./scripts/parse_jacoco.py --changed --uncovered-lines`
  - Inspect target class: `./scripts/parse_jacoco.py --class <ClassName> --uncovered-lines`
  - Inspect classes below threshold: `./scripts/parse_jacoco.py --threshold 95.0`
  - Enforce quality gates (global + per-class floors): `./scripts/parse_jacoco.py --fail-under-gates`

---

## 5. Behavioral Testing & Ergonomics

* **Zero-Reflection & Anti-Synthetic-Seams Policy:** Tests must verify observable behaviors through public APIs; using reflection (`field.setAccessible(true)`), weakening private methods to package-private for test access, or adding artificial subclassing seams to game coverage is strictly prohibited.
* **Canonical Fixtures:** Complex records (4+ fields) must use `TaskRunMother`, `StepAuditMother`, `WorktreeStateMother`, `WorktreeTestFixture`, `PullRequestRefMother`, `ReviewThreadMother`, and `SonarIssueMother` instead of repeating inline builder code. CLI unit tests (`*CommandTest`) must always target `@TempDir` via `--dir=<tempDir>` so unit tests never allocate worktrees inside the host repository.
* **Script Test Parity & Tool Standards:** Python automation scripts in `scripts/` must have companion unit test suites under `tests/scripts/` and be documented in `AGENTS.md` and skills. Ad-hoc inline scripts (`python3 -c`) for tool execution are strictly prohibited.
