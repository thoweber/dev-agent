# dev-agent Test Architecture & Engineering Standards

> **Master Reference:** Consult [PROJECT_CONTEXT.md](../../PROJECT_CONTEXT.md), [01-architecture-invariants.md](01-architecture-invariants.md), [02-coding-standards.md](02-coding-standards.md), and [03-quality-and-slas.md](03-quality-and-slas.md).

---

## 1. Testing Pyramid & Multi-Tier Strategy

Every component in `dev-agent` must be tested across a structured 3-tier pyramid. Tests must be fast, isolated, and deterministic.

```mermaid
flowchart TD
    L3["Level 3: Native Binary & Subprocess CLI (&lt;50ms cold boot, Mandrel AOT)"]
    L2["Level 2: Integration & Architecture (ArchUnit, H2 Programmatic Tx, Path Jail)"]
    L1["Level 1: Fast Unit Tests (&lt;10s inner loop, Mockito, AssertJ, In-Memory)"]
    L1 --> L2
    L2 --> L3
```

### Level 1: Fast Unit & In-Memory Tests ($< 10\text{ s}$)
* **Scope:** Individual classes, validators, parsers, cognitive memory stores, and domain SPI implementations.
* **Execution:** Fast inner-loop Maven execution: `./mvnw test -Dtest=*Test`.
* **Mocks:** Use Mockito (`@Mock`, `mock(...)`) or lightweight in-memory stubs for external boundaries.
* **1-to-1 Mapping:** Every production class in `src/main/java` MUST have a dedicated test class in `src/test/java` matching the exact package structure and named `<TargetClassName>Test.java`.

### Level 2: Component Integration & Architecture Governance ($< 15\text{ s}$)
* **Scope:** Architecture invariant checks ([`AgentArchitectureTest`](../../src/test/java/guru/thomasweber/devagent/AgentArchitectureTest.java) including `statusAndLogsCommandsMustNotAccessPersistenceOrJpa`), filesystem sandbox boundary checks ([`WorkspaceJailValidatorTest`](../../src/test/java/guru/thomasweber/devagent/workspace/WorkspaceJailValidatorTest.java)), real Git worktree isolation checks ([`GitWorktreeIntegrationIT`](../../src/test/java/guru/thomasweber/devagent/workspace/GitWorktreeIntegrationIT.java)), CLI subprocess telemetry checks ([`DetachedWorkerIT`](../../src/test/java/guru/thomasweber/devagent/cli/DetachedWorkerIT.java)), real Quarkus-LangChain4j AiService proxy checks ([`RemoteAiServicesIT`](../../src/test/java/guru/thomasweber/devagent/remote/RemoteAiServicesIT.java), [`GatekeeperAiServiceIT`](../../src/test/java/guru/thomasweber/devagent/cognitive/GatekeeperAiServiceIT.java)), remote PR/CI/SonarCloud/CodeRabbit delivery pipeline checks ([`RemoteDeliveryPipelineIT`](../../src/test/java/guru/thomasweber/devagent/remote/RemoteDeliveryPipelineIT.java)), and in-memory H2 database persistence ([`StatePersistenceIT`](../../src/test/java/guru/thomasweber/devagent/entity/StatePersistenceIT.java), [`MetricLogEntityIT`](../../src/test/java/guru/thomasweber/devagent/entity/MetricLogEntityIT.java)). Every JPA `@Entity` MUST have a dedicated/companion `*IT` verifying real schema persistence (`jpaEntitiesMustHaveIntegrationTests`), and every `@RegisterAiService` MUST have an L2 `@QuarkusTest` `*IT` injecting the real proxy without `@InjectMock` (`aiServicesMustHaveRealQuarkusProxyIntegrationTest`).
* **Execution:** Executed via Surefire or Failsafe: `./mvnw test '-Dtest=*IT,!Native*IT,AgentArchitectureTest'`.
* **Programmatic Isolation:** Integration tests requiring Hibernate or Panache operations must use programmatic transaction boundaries (`QuarkusTransaction.requiringNew()`) to prevent session pollution.

### Level 3: Native Executable & Subprocess CLI Tests
* **Scope:** Verifies the Ahead-of-Time (AOT) GraalVM Mandrel native binary (`~/.local/bin/dev-agent`).
* **SLA Verification:** Asserts $< 50\text{ ms}$ cold start boot latency and confirms reflection metadata (`@RegisterForReflection`) works in native images without `ClassNotFoundException` or reflection lookup failures.
* **Annotation:** Native integration test suites must extend Level 2 suites or use `@QuarkusIntegrationTest`.

---

## 2. Test Coding & Ergonomics Invariants

### 1. BDD Display Names (`Given-When-Then`) & Focused Single-Scenario Tests
All test methods MUST declare `@DisplayName` following the rigid convention:
```java
@Test
@DisplayName("Given [precondition] - when [action/trigger] - then [expected outcome]")
void testMethodName() { ... }
```
* **No Kitchen-Sink Tests:** Do NOT bundle 4+ orthogonal failure/edge scenarios onto shared mutable mocks inside one giant `@Test` method; isolate distinct failure modes cleanly or use `@ParameterizedTest`.
* **No Empty Constructor Padding:** Never pad coverage with hollow `assertThat(new X()).isNotNull()` calls; default constructors must exercise real defaults or collaborator behavior.

### 2. AssertJ Assertion Standard
* Use AssertJ (`assertThat(...)`, `assertThatThrownBy(...)`) exclusively.
* Never use JUnit assertions (`org.junit.jupiter.api.Assertions.*`).
* Use fluent, domain-specific assertions (e.g., `hasSize(...)`, `isRegularFile()`, `contains(...)`, `isInstanceOf(...)`).

### 3. Zero-Reflection & Anti-Synthetic-Seams Invariant (Black-Box Behavioral Verification)
* Tests must exercise production components strictly through public APIs and defined contracts.
* **Prohibition of Reflection:** Using reflection (`field.setAccessible(true)` or `Method.invoke`) to read or mutate internal state (such as private message lists or caches) is **strictly prohibited**.
* **Prohibition of Synthetic Seams:** Never introduce artificial indirection methods (such as `createBuffer()`, `startProcess()`, or artificial factory wrappers) into production classes whose only reason for existence is to be overridden in test subclasses to force error handling branches.
* **Encapsulation Preservation:** Never downgrade access modifiers from `private` to package-private purely so a test class can invoke private helper methods directly. Tests must verify the component's observable output and side effects through public entry points.
* **Dead / Defensive Branch Elimination:** If internal defensive code (e.g. null-checks on exceptions that never have null messages, or catch blocks for checked exceptions never thrown) cannot be driven through public methods, eliminate or simplify the dead defensive code in production rather than compromising production architecture with artificial test hooks.

### 4. Canonical Test Data Builders, Object Mothers & `JacksonTestFixture`
* Domain records with 4 or more fields (such as [`TaskRun`](../../src/main/java/guru/thomasweber/devagent/model/TaskRun.java) or [`StepAudit`](../../src/main/java/guru/thomasweber/devagent/model/StepAudit.java)) must not be constructed repeatedly with ad-hoc builders inside test methods.
* Shared test factories (e.g., `TaskRunMother`, `StepAuditMother`, `WorktreeStateMother`, `WorktreeTestFixture`, `PullRequestRefMother`, `ReviewThreadMother`, `SonarIssueMother`) in `src/test/java/guru/thomasweber/devagent/testutil/` must be used to supply valid fixtures with sensible defaults:
* **`@NullMarked` Fixture & Mock Hygiene:** Tests and `*Mother` factories targeting `@NullMarked` production APIs MUST pass valid empty/default values (`""`, `List.of()`, `Instant.EPOCH`) rather than `null`, and MUST NOT stub internal `@NullMarked` collaborators with `.thenReturn(null)`. Reserve `null` inputs/returns strictly for explicit external-boundary contracts (AI service proxies, JPA `@Entity` columns/finders, wire DTOs, JDK `@Nullable` APIs, `@Tool` inputs, and security fail-fast boundaries).
* **Jackson & Service Wiring Fixtures:** Level 1 unit tests MUST reuse [`JacksonTestFixture`](../../src/test/java/guru/thomasweber/devagent/testutil/JacksonTestFixture.java) (`objectMapper()`, `stateSocketService()`, `stateSyncService()`) rather than calling `new ObjectMapper()` or `JsonMapper.builder()` inline; `@QuarkusTest` integration tests (`*IT`) MUST use `@Inject ObjectMapper` (enforced via `productionAndIntegrationClassesMustInjectObjectMapper` and `unitTestsMustReuseJacksonTestFixture` in `AgentArchitectureTest`).
```java
// Preferred: Clean, descriptive, self-documenting
TaskRun crashed = TaskRunMother.crashed("TASK-001", TaskStatus.RED_TEST);
StepAudit step = StepAuditMother.toolExecution(1, "mvn_test", "mvn test", "SUCCESS", 0);

// Forbidden: 10 lines of repetitive builder plumbing repeated across test methods
```

### 5. Programmatic Test Transaction Protocol
> [!IMPORTANT]
> Test methods (`@Test`) and lifecycle methods (`@BeforeEach`, `@AfterEach`) must **NEVER** be annotated with `@Transactional`. Production services manage their own transaction boundaries.

When tests must seed data or query Panache entities, use programmatic transactions:
```java
@BeforeEach
void setUp() {
    QuarkusTransaction.requiringNew().run(() -> {
        StepAuditEntity.deleteAll();
        TaskRunEntity.deleteAll();
    });
}
```

### 6. Specification-First State Ordering & Toggle Matrix
* **Temporal Ordering Assertions:** Multi-stage orchestrators MUST assert exact milestone execution order via `Mockito.inOrder(...)` (or ordered domain/telemetry event logs), rather than checking only final state flags.
* **Boolean Toggle & Escalation Matrix:** Every boolean configuration flag and escalation state (e.g. `draft: true/false`, `enabled: true/false`, `offline: true/false`, `humanInterventionRequired: true/false`) MUST have paired happy and negative path tests derived strictly from specifications before writing implementation code.
* **No Bug-Mirroring Tests:** Reject tests whose assertions encode contradictory or spec-violating invariants (such as promoting a PR to Ready for Review when human intervention is required).

---

## 3. Subsystem Boundary Testing Standards

### 1. Filesystem Sandboxing & Path Jail Verification
* Tests interacting with the filesystem must strictly use JUnit `@TempDir Path tempDir`. Never touch `user.dir` or create files in real project directories.
* Boundary tests for path handling must explicitly verify:
  1. Jailbreak attempts with parent directory traversal (`../../etc/passwd`).
  2. Forbidden write targets (e.g., `.git/**`, `~/.config/dev-agent/**`).
  3. Intermediate and direct symbolic links (must throw `SecurityException`).
  4. Strongly-typed [`RepoPath`](../../src/main/java/guru/thomasweber/devagent/workspace/RepoPath.java) wrapping and canonical root relativization.

### 2. Subprocess & Overflow Buffer Testing
* Tests verifying process forks must use [`SubprocessExecutor`](../../src/main/java/guru/thomasweber/devagent/workspace/SubprocessExecutor.java) with explicit short timeouts (`Duration.ofMillis(...)`).
* Must test process destruction (`destroyForcibly()`) upon timeout or thread interruption.
* Two-tier stream buffer tests ([`BoundedOverflowBufferTest`](../../src/test/java/guru/thomasweber/devagent/workspace/BoundedOverflowBufferTest.java)) must verify:
  * In-memory tier ($< 1\text{ MB}$).
  * Temporary disk spillover ($1\text{ MB} - 10\text{ MB}$).
  * Content truncation beyond max capacity ceiling ($10\text{ MB}$).

### 3. Secret Redaction Quarantine Sinks
* Secret scrub tests must ensure sensitive tokens (GitHub PATs, OpenAI keys, Gemini tokens, Bearer tokens, private PEM keys) are replaced with `***REDACTED_CREDENTIAL***`.
* Persistence sinks must strictly verify that audit entities accept only [`SanitizedOutput`](../../src/main/java/guru/thomasweber/devagent/workspace/SanitizedOutput.java) value objects.

---

## 4. Multi-Language Automation Script Parity & Tool Execution Governance

> [!NOTE]
> Autonomous guardrails, PR review parsers, and coverage checkers written in Python (`scripts/*.py`) are first-class engineering components and must not be committed without unit tests.

* **Tool Execution Standard:** Autonomous agents MUST prefer chaining standard CLI tools (e.g., `gh` with `jq`, `gh api ... --jq '...'`, `git`, `grep`, `sed`, `awk`, `curl | jq`) over ad-hoc scripts. Ad-hoc inline Python commands (`python3 -c "..."`) are strictly prohibited.
* **First-Class Script Lifecycle:** If an operational requirement genuinely requires custom scripting:
  * The script MUST be authored in `scripts/<script_name>.py`.
  * Dedicated unit test suites MUST be authored under `tests/scripts/test_<script_name>.py`.
  * The script MUST be documented in `AGENTS.md` (Section 2) and the appropriate skills.
* Existing Python automation scripts and test pairs:
  * [`scripts/check_pr_reviews.py`](../../scripts/check_pr_reviews.py) $\rightarrow$ `tests/scripts/test_check_pr_reviews.py`
  * [`scripts/parse_jacoco.py`](../../scripts/parse_jacoco.py) $\rightarrow$ `tests/scripts/test_parse_jacoco.py`
  * [`scripts/check_sonarcloud.py`](../../scripts/check_sonarcloud.py) $\rightarrow$ `tests/scripts/test_check_sonarcloud.py`
  * [`scripts/verify_import_hygiene.py`](../../scripts/verify_import_hygiene.py) $\rightarrow$ `tests/scripts/test_verify_import_hygiene.py`
  * [`scripts/verify_markdown_links.py`](../../scripts/verify_markdown_links.py) $\rightarrow$ `tests/scripts/test_verify_markdown_links.py`
* Script tests must be executed locally and in CI using `python3 -m unittest discover -s tests/scripts`.
* Must cover parsing edge cases (code fences, nested markdown blockquotes, horizontal rules, pagination headers, and zero-coverage XML files).

---

## 5. Mandatory TDD & Quality Gate Verification Loop

All engineering modifications must follow the 3-phase Test-Driven Development (TDD) cycle:

1. **RED Phase:** Author failing unit or integration tests reproducing the bug or defining the new SPI/feature. Run `./mvnw spotless:apply && ./mvnw test -Dtest=*Test` to confirm expected failure.
2. **GREEN Phase:** Implement the minimal production code necessary to satisfy the test assertions.
3. **REFACTOR Phase:** Run `./mvnw spotless:apply`, execute all test suites, and enforce quality gates:
   * **Global Coverage Gates:** Line $\ge 95.0\%$, Condition/Branch $\ge 90.0\%$
   * **Per-Class Floors (enforced by `--fail-under-gates`):** Line $\ge 85.0\%$ (non-`*Entity` classes with $\ge 25$ lines), Condition/Branch $\ge 80.0\%$ (non-`*Entity` classes with $\ge 5$ branches)
   * **Audit Commands:**
     - Enforce quality gates (global + per-class floors): `./scripts/parse_jacoco.py --fail-under-gates`
     - Inspect branch changes + uncovered lines: `./scripts/parse_jacoco.py --changed --uncovered-lines`
     - Inspect target class: `./scripts/parse_jacoco.py --class <ClassName> --uncovered-lines`
     - Deficit classes breakdown: `./scripts/parse_jacoco.py --threshold 95.0`
   * **Architecture Check:** `./mvnw test -Dtest=AgentArchitectureTest`
