# dev-agent Coding Standards & Patterns

## 1. Separation of Concerns & Hexagonal Alignment (`ADR-015` — Top Priority)
* **Single Clear Responsibility (Non-Negotiable):** Separation of Concerns (SoC) is the highest architectural and class-design priority. Every class MUST have one focused, clearly named responsibility aligned with our target **Hexagonal Architecture**:
  * **Domain Core (`model/`):** Pure immutable models and value objects with zero adapter dependencies (`ADR-014`).
  * **Cognitive / Application Core (`cognitive/`):** Reasoning, BM25 ADR retrieval, gatekeeping, and loop control—never depending on `remote/`, `entity/`, `cli/`, or `gui/`.
  * **Driving Adapters (`cli/`, `gui/`, `tool/`):** User CLI commands, UI endpoints, and sandboxed `@Tool` entrypoints.
  * **Driven Ports & Outbound Adapters (`spi/`, `workspace/`, `entity/`, `remote/`):** Orthogonal build/framework SPIs (`spi/`), local filesystem/rules/worktree/process boundaries (`workspace/`), persistence (`entity/`), and remote API gateways/downloaders/credentials (`remote/`).
* **Prohibition of Catch-All Helpers:** Generic `*Helper`, `*Support`, `*Utils`, or overloaded `*Factory`/`*Resolver` classes that bundle unrelated responsibilities across hexagonal layers (for example, mixing cognitive ADR retrieval, workspace rules scanning, build verification, and Git pushing; or mixing HTTP proxy construction, log downloading, and auth formatting) are strictly forbidden. When distinct callers depend on disjoint subsets of a class, decompose it into dedicated, domain-named beans in their proper hexagonal layer.
* **Pragmatic SOLID & CUPID Balance:** Other SOLID (OCP, LSP, ISP, DIP) and CUPID (Composable, Unix-like, Predictable, Idiomatic, Domain-based) principles apply as guiding standards, especially SPI extensibility (`ADR-002`) and constructor injection, but must be balanced pragmatically—avoid speculative single-implementation interfaces or excessive micro-indirection where a concrete focused bean suffices.

## 2. Java 25 & Quarkus 3.40 Conventions
* Use modern Java 25 constructs: immutable `record` for Value Objects, DTOs, and verdicts; sealed interfaces for domain events; pattern matching in `switch`.
* **Constructor Injection:** Always pass dependencies as constructor arguments rather than annotating fields with `@Inject`. Declare all injected dependency fields as `final` and use `@RequiredArgsConstructor`.
* **Injected Jackson `ObjectMapper`:** Production services and CLI commands requiring JSON serialization MUST inject Quarkus's CDI-managed `ObjectMapper` via their `@Inject` constructor rather than calling `new ObjectMapper()`, `JsonMapper.builder()`, or `createDefaultObjectMapper()` fallbacks (enforced via `AgentArchitectureTest`).
* Use `@ApplicationScoped` for CDI singletons and tools.
* **ArchUnit Native Compliance:**
  * All tools (`@Tool`) MUST be declared in `@ApplicationScoped` classes.
  * All classes and records residing in `..model..`, `..entity..`, `..remote..`, or `..gui..` MUST be annotated with `@RegisterForReflection`.

## 3. Strongly-Typed Value Objects & Complex Record Builder Standard
* **Eliminate Primitive & String Obsession:** Never pass raw `String`, `long`, `Long`, or `BigDecimal` for core domain concepts where a strongly-typed value object exists or belongs (`TaskId`, `ProjectId`, `BranchName`, `TargetDir`, `CommitSha`, `CommitMessage`, `Pid`, `ModelCost`, `ChatMessage`, `RepoPath`, `SanitizedOutput`). Group co-occurring values (e.g., `tokens` + `usd` into `ModelCost`) and keep public service method parameter lists $\le 5$ (use request records beyond that).
* **Complex Record Builder Standard:** Any `record` or Value Object containing 4 or more fields (e.g., `GateVerdict`, `AgentState`, `StepAuditEntity`) MUST be annotated with `@Builder(toBuilder = true)`. Positional `new Record(...)` calls for complex records are forbidden — instantiation MUST use `Record.builder()...build()` or `record.toBuilder()`. When default values are needed for `@NullMarked` records, initialize them via an overridden `public static <Record>Builder builder()` factory method rather than coalescing `null` in the compact constructor (and avoid nested `<Record>Builder` field declarations that trigger Sonar `java:S1068`/`java:S9438`).
* **Nullability Hygiene (`@NullMarked` + NullAway + ArchUnit):** Structural nullability invariants are enforced automatically (`productionPackagesMustBeNullMarked`, `nonPrivateMethodsMustNotReturnNullable`, `methodsAndConstructorsMustNotAcceptOptionalParameters`, `fieldsMustNotBeOfTypeOptional`). Within `@NullMarked` packages:
  * **Eliminate Redundant Null Checks:** Never add `Objects.requireNonNull(...)`, `Objects.requireNonNullElse*`, `isNull(...)`, or `nonNull(...)` on `@NonNull` parameters, records, or CDI-injected collaborators. Restrict null checks strictly to genuine external boundaries (JDK `@Nullable` methods such as `Path.getParent()`/`getFileName()`/`Map.get()`/`Throwable.getMessage()`, wire `*Dtos`, JPA `@Entity` columns & Panache `find*()` mappers, LangChain4j AI/Tool boundaries, Picocli `@Spec`/`@ParentCommand`, explicit path-jail/security fail-fast validation, and `private @Nullable` internal state).
  * **No Unjustified `@Nullable` Parameters:** Keep `@Nullable` strictly quarantined to `private` state/helpers (and Picocli framework fields) so `null` never escapes; avoid `@Nullable` parameters on public or package-private signatures by using overloaded constructors or normalizing at external boundaries.
* **Manual Boundary Null Checks & No Ternaries:** At genuine boundaries/internal `@Nullable` checks, use `isNull(val)` or `nonNull(val)` with static imports (`import static java.util.Objects.isNull; import static java.util.Objects.nonNull;`), `Objects.requireNonNullElse(...)` / `Objects.requireNonNullElseGet(...)`, `Objects.toString(...)`, and explicit `if`/`else` or `switch` statements instead of ternary expressions (`? :`). Nested ternaries are strictly forbidden.
* **Optional Return Types:** Use `Optional<T>` for query methods that may not produce a value.
* **Empty Collections:** Never return `null` for collection return types — always return an immutable empty collection (`List.of()`, `Set.of()`, `Map.of()`).

## 4. Strongly-Typed Domain Exceptions
* Production code MUST NEVER throw raw `RuntimeException` or `Exception`. Throw specific domain exceptions (e.g., `SecurityException`, `WorkspaceException`, `BuildExecutionException`).
* Catch low-level technical exceptions at boundaries and wrap them with rich diagnostic context.

## 5. Production Encapsulation & Prohibition of Synthetic Seams
* **Strict Encapsulation Invariant:** Internal helper methods, state mutators, and stream drainers that belong strictly to class mechanics MUST remain `private`. Weakening visibility to package-private purely so a test class can invoke them directly is strictly forbidden.
* **Prohibition of Synthetic Seams:** Never introduce artificial indirection methods (e.g., `createBuffer()`, `startProcess()`, artificial factory wrappers) whose sole purpose is allowing test subclasses to override them and inject synthetic exceptions.
* **Unreachable Defensive Code Remediation:** If a defensive branch (such as catching an exception that cannot be thrown, or checking null on an API that never returns null) cannot be reached through the component's public contract, eliminate the dead branch or simplify the logic in production code rather than gaming coverage with synthetic test hooks.

## 6. Test Engineering & Testing Standards
* **Detailed Testing Standards:** Refer to [05-testing-standards.md](05-testing-standards.md) for full testing pyramid tiers, fixture standards, and invariants.
* **Dedicated 1-to-1 Unit Test Files:** Every production class MUST have its own dedicated 1-to-1 unit test class (`<TargetClassName>Test.java`).
* **Given-When-Then Display Names:** All `@Test` methods MUST use `@DisplayName("Given [precondition] - when [action/trigger] - then [expected outcome]")`.
* **AssertJ Assertions:** Use AssertJ (`assertThat()`, `assertThatThrownBy()`) exclusively. `org.junit.jupiter.api.Assertions` is strictly forbidden.
* **Mandatory Quality Gates:** Overall repository code coverage MUST satisfy Line $\ge 95.0\%$ and Branch $\ge 90.0\%$ (see [03-quality-and-slas.md](03-quality-and-slas.md) and [05-testing-standards.md](05-testing-standards.md)).

## 7. Import Hygiene & Prohibition of Inline Fully Qualified Class Names
* **Explicit Imports Standard:** Always import types explicitly at the top of the file rather than using inline fully qualified references (e.g., `import java.util.concurrent.atomic.AtomicReference;` instead of `java.util.concurrent.atomic.AtomicReference<...>`).
* **Clean Code Invariant:** Inline fully qualified class names clutter source code and obscure architectural dependencies. They are strictly prohibited across both production and test files.
* **Collision Disambiguation Exception:** An inline fully qualified type reference is permitted solely when disambiguating two classes that share the exact same simple name within the same file and cannot be resolved through aliasing.

## 8. Tool Execution & Scripting Governance
* **Prefer Standard Tool Combinations:** For operational commands, querying GitHub APIs, inspecting review threads, or parsing JSON data, agents MUST prefer standard tool chaining (e.g., `gh` with `jq`, `gh api ... --jq '...'`, `git`, `grep`, `sed`, `awk`, `curl | jq`) over ad-hoc scripts.
* **Prohibition of Ad-Hoc Scripts:** Running inline Python snippets (`python3 -c "..."`) or creating ephemeral scratch scripts to inspect or manipulate state is strictly prohibited.
* **First-Class Script Lifecycle:** If a workflow genuinely requires custom scripting:
  1. Author the script cleanly in `scripts/<script_name>.py`.
  2. Implement unit tests in `tests/scripts/test_<script_name>.py` (verified via `python3 -m unittest discover -s tests/scripts`).
  3. Document the script and its flags in `AGENTS.md` (Section 2) and the appropriate skills in `.agents/skills/`.

## 9. Remote Pagination, Log Tail Preservation & Polling State Machines
* **Bounded Multi-Page / Cursor Exhaustion:** Every remote list or GraphQL query in `remote/` gateways MUST paginate until empty/total reached with a bounded page ceiling and seen-cursor cycle check, accompanied by a multi-page (`> 1` page) unit test in its companion `*GatewayTest`.
* **Tail-Preserving Log Truncation:** Prompt and diagnostic log truncation exceeding character budgets MUST retain the **tail** (end) of the log where compiler/test failure summaries appear, never slicing from the head, and MUST include a `length > limit` unit test.
* **Transient Pending States & Post-Push Synchronization:** Remote polling state machines MUST distinguish transient pending states (`NONE`, startup `NOT_DETECTED` grace window, `in_progress`) from terminal failures and wait for dependent post-push CI runs to complete before re-evaluating downstream scanners (SonarCloud).
