# Technical Architecture Specification: Generalized Full-Stack Dev-Agent (`dev-agent`)

---

## 1. Executive Summary & Foundational Paradigm

The **Generalized Dev-Agent** (`dev-agent`) is an autonomous software engineering CLI, pair programmer, and quality orchestrator built on **Quarkus 3.40.x**, **Picocli**, and **Quarkus-LangChain4j**.

The system operates as an **independent developer infrastructure tool** hosted in its own repository, compiled via GraalVM/Mandrel into a globally installed native executable (`~/.local/bin/dev-agent`) targeting **<50 ms** cold boot across **Tier-1 platforms (`Linux`, `macOS`, and `WSL2` with PowerShell toast bridge via `WSL_DISTRO_NAME`)**; native Win32 packaging is deferred to the Future Backlog. Target repositories serve strictly as execution workspaces governed by declarative configuration and architectural knowledge in `./.agents/` and `docs/adr/`.

```
                     ┌────────────────────────────────────────────────────────┐
                     │            User Invocation / CI Trigger                │
                     │   (e.g., dev-agent feature "Add Metrics Dashboard")    │
                     └───────────────────────────┬────────────────────────────┘
                                                 │
                                                 ▼
┌─────────────────────────────────────────────────────────────────────────────────────────────────────────┐
│ HOST RUNTIME & AUTO-DETECTION LAYER (quarkus-picocli & GraalVM Native)                                  │
│                                                                                                         │
│  Picocli CLI Engine ──► Dynamic Workspace Auto-Detector ──► Configuration Cascade Service               │
│  (init, plan, feature,  (Repo Root, Build SPI, Rules)       (CLI > ENV > ~/.config > .agents > App)     │
│   resume, status, logs, abort, metrics; planned: doctor, eval, chat, mcp-serve)                         │
└────────────────────────────────────────┬────────────────────────────────────────────────────────────────┘
                                         │ CDI Injection
                                         ▼
┌─────────────────────────────────────────────────────────────────────────────────────────────────────────┐
│ TWO-AXIS EXTENSIBILITY & EXECUTION LAYER                                                                │
│                                                                                                         │
│  Axis 1: BackendBuildSystem & FrontendBuildSystem SPIs   Axis 2: BackendFrameworkConvention SPI        │
│  • MavenBuildSystem (Active) / Gradle (Extension)        • QuarkusConvention (Cycle 5B+) / Spring Boot  │
│  • NpmBuildSystem (Future Backlog)                       • AngularConvention (Future Backlog)           │
└────────────────────────────────────────┬────────────────────────────────────────────────────────────────┘
                                         │ Tool Dispatches
                                         ▼
┌─────────────────────────────────────────────────────────────────────────────────────────────────────────┐
│ COGNITIVE ORCHESTRATION & SEMANTIC LAYER (quarkus-langchain4j)                                          │
│                                                                                                         │
│  ┌────────────────────────┐      ┌─────────────────────────┐      ┌──────────────────────────────────┐  │
│  │ Universal Planner      │      │ Universal Coder         │      │ Invariant & Security Gates       │  │
│  │ (lead-dev / Pro Model) │ ───► │ (coder / Sonnet)        │ ◄──► │ ArchitectGate (Temp 0) +         │  │
│  │ High-Context Breakdown │      │ Java TDD + Error Prone  │      │ SecurityEngineer (Cycle 9)       │  │
│  └────────────────────────┘      └────────────┬────────────┘      └──────────────────────────────────┘  │
│                                               │                                      ▲                  │
│  Typed UI Events (ADR-016) & Pre-Commit OSV   │                  Pure-Java Lexical Retrieval (BM25)     │
│  & Secret/Entropy Gate (ADR-018)              │                  (Zero-JNI RAG + Caffeine Gate Cache)   │
└────────────────────────────────────────┬──────┴──────────────────────────────────────┬──────────────────┘
                                         │
                                         ▼
┌─────────────────────────────────────────────────────────────────────────────────────────────────────────┐
│ ISOLATION, STATE & PROCESS TOPOLOGY LAYER                                                               │
│                                                                                                         │
│  Dedicated Git Worktrees (.git/dev-agent-worktrees/<task-id>/) ──► Ephemeral State Socket (state.json)     │
│  • Non-blocking workspace concurrency (main stays clean)      • Non-locking CLI telemetry reads         │
│  • Build isolation: -Dproject.build.directory=target-agent    • Central H2 DB (~/.config/dev-agent/)    │
│  • Concurrency Gate: max-concurrent-workers = 2              • Auto-Projected Markdown (.agents/runs/) │
└────────────────────────────────────────┬────────────────────────────────────────────────────────────────┘
                                         │
                                         ▼
┌─────────────────────────────────────────────────────────────────────────────────────────────────────────┐
│ REMOTE AUTOMATION, QUALITY GATES & UNIFIED LEARNING LOOP                                                │
│                                                                                                         │
│  • Declarative GitHub/SonarCloud/OSV REST & GraphQL Gateways (Draft PRs, CI/Sonar Healing, Promotion)   │
│  • CodeRabbit 3-Way Triage (Fix, ADR Rebuttal, Dismissal) via GraphQL Node ID thread resolution         │
│  • Unified Pre-Push + Post-Push conductPostMortem (.agents/lessons/ + .agents/rules/learned/) [ADR-017] │
│  • Lazy JLine 3 TUI (Cycle 7) | Future Backlog: Vert.x Web Diff (:9999) & OpenAPI -> TS Sync           │
└─────────────────────────────────────────────────────────────────────────────────────────────────────────┘
```

### Core Architectural Invariants

1. **Engine vs. Knowledge Separation**: The CLI engine contains **zero hardcoded project domain rules, framework keywords, or fixed documentation paths**. The binary is a zero-knowledge execution engine; target projects provide their declarative guidelines in `.agents/rules/` and architecture decision records in `docs/adr/`.
2. **Two-Axis Open-Closed Principle (OCP)**: Build tooling (Maven, npm) and framework idioms (Quarkus, Angular) are decoupled into independent Service Provider Interfaces (SPIs). Adding Gradle, pnpm, Spring Boot, or React requires implementing isolated SPI beans with zero modifications to orchestrator, database, worktree, or CLI commands.
3. **Workspace Concurrency & Physical Isolation**: Background execution runs strictly inside dedicated Git worktrees (`.git/dev-agent-worktrees/<task-id>/`) with build output slicing (`target-agent/`). The developer's primary working tree (`user.dir`) remains unlocked, untouched, and unpolluted.
4. **Zero-JNI Native Safety**: Local semantic rule discovery (pure-Java lexical BM25 inverted index), secret/entropy scanning, and `OSV.dev` dependency vulnerability lookups run strictly in-process without Python, Go, or ONNX JNI dependencies, preserving cross-OS native compilation across Linux, macOS, and WSL2.
5. **Unified Pre-Push + Post-Push Learning Loop (`ADR-017`)**: Post-mortem rule distillation captures deltas across *both* internal AI review gates (`UniversalArchitectGatekeeperAiService` and Cycle 9's `SecurityEngineerAiService`) and remote PR gates (CI, SonarCloud, CodeRabbit, human overrides), writing human-reviewed rules (`status: proposed` -> `ACTIVE`) to `.agents/rules/learned/` and skipping clean runs at `$0.00`.
6. **Multi-Tenancy & Ephemeral State Sockets**: Global relational state resides in a strict ACID embedded H2 database (`~/.config/dev-agent/data/agent.mv.db`, Cycle 6 tuned with `RETENTION_TIME=0` and compressed `StepAuditPayloadEntity` BLOBs) namespaced by `ProjectId`. Foreground CLI read commands inspect atomic `state.json` heartbeats inside worktrees without contending on MVStore locks.
7. **Typed UI Event Decoupling & Zero-Binary Security (`ADR-016`, `ADR-018`)**: Cognitive loops emit immutable typed UI events (`TokenDeltaEvent`, `ToolStartedEvent`, `DiffApprovalEvent`, `DiagnosticEvent`, `CostUpdatedEvent`) so headless CLI runs preserve $<50\text{ ms}$ cold boot while Cycle 7's lazy JLine 3 TUI attaches seamlessly; deterministic pre-commit secret/entropy and `OSV.dev` checks run in-process before AI review or commit.

---

## 2. Two-Axis Extensibility Architecture (Build & Framework SPIs)

To guarantee that the agent begins with a hardened **Quarkus/Maven** engine across Cycles 1–9 while remaining open for **Gradle**, **pnpm**, **yarn**, **bun**, **Spring Boot**, **Angular**, or **React** (frontend extensions deferred to the Future Backlog), capabilities are split into two orthogonal CDI extension axes.

```
┌────────────────────────────────────────────────────────────────────────────────────────┐
│ HOST ORCHESTRATOR / EXECUTION TOOL PROXY                                              │
└───────────────────────────────────────────┬────────────────────────────────────────────┘
                                            │ Resolves via Capability Detection
                     ┌──────────────────────┴──────────────────────┐
                     ▼                                             ▼
┌──────────────────────────────────────────┐  ┌──────────────────────────────────────────┐
│ Axis 1: BuildSystemStrategy (SPI)        │  │ Axis 2: FrameworkConvention (SPI)        │
├──────────────────────────────────────────┤  ├──────────────────────────────────────────┤
│ + boolean isApplicable(Path root)        │  │ + boolean isApplicable(Path root)        │
│ + String resolveExecutable(Path root)    │  │ + String getFrameworkName()              │
│ + List<String> buildCompileCommand(...)  │  │ + String getPersonaInstructions()        │
│ + List<String> buildTestCommand(...)     │  │ + List<String> getBaselineInvariants()   │
│ + SanitizedLog sanitizeOutput(...)       │  │ + List<String> getTestExclusionFlags()   │
└────────────────────┬─────────────────────┘  └────────────────────┬─────────────────────┘
                     │                                             │
      ┌──────────────┴──────────────┐               ┌──────────────┴──────────────┐
      ▼                             ▼               ▼                             ▼
┌──────────────┐             ┌──────────────┐ ┌──────────────┐             ┌──────────────┐
│ MavenBuild-  │ (Active)    │ GradleBuild- │ │ Quarkus-     │ (Cycle 5B+) │ SpringBoot-  │
│ System       │             │ System       │ │ Convention   │             │ Convention   │
└──────────────┘             └──────────────┘ └──────────────┘             └──────────────┘
┌──────────────┐             ┌──────────────┐ ┌──────────────┐             ┌──────────────┐
│ NpmBuild-    │ (Future)    │ PnpmBuild-   │ │ Angular-     │ (Future)    │ React-       │
│ System       │             │ System       │ │ Convention   │             │ Convention   │
└──────────────┘             └──────────────┘ └──────────────┘             └──────────────┘
```

### Axis 1: Build Tooling Execution SPI (`BuildSystemStrategy.java`)

```java
public interface BackendBuildSystem {
    int priority();
    boolean isApplicable(Path projectRoot);
    String resolveExecutable(Path projectRoot);
    List<String> buildCompileCommand(Path projectRoot, String modulePath, String targetDir);
    List<String> buildTestCommand(Path projectRoot, String modulePath, String testPattern, String targetDir);
    SanitizedLog sanitizeOutput(String rawStdout, String rawStderr);
}

public interface FrontendBuildSystem {
    int priority();
    boolean isApplicable(Path frontendRoot);
    String resolveExecutable(Path frontendRoot);
    List<String> buildTypeCheckCommand(Path frontendRoot);
    List<String> buildTestCommand(Path frontendRoot, String testPattern);
    List<String> buildClientCodegenCommand(Path frontendRoot, Path openApiSchema, Path targetDir);
    SanitizedLog sanitizeOutput(String rawStdout, String rawStderr);
}
```

#### Active Implementations (Cycles 1–5 Vertical Slice)

1. **`MavenBuildSystem`** (Active - Cycle 1):
   * Probes for `./mvnw` $\rightarrow$ `mvn`.
   * Enforces `-Dproject.build.directory=target-agent` to slice build targets.
   * Derives `-pl <relative-module-path> -am` for multi-module reactors; omits `-pl` for single-module repositories.
   * Injects Surefire memory limits: `-DargLine="-Xmx512m -XX:+TieredCompilation -XX:TieredStopAtLevel=1"`.
   * Sanitizes output by dropping download progress and task execution headers, isolating `[ERROR]` compilation lines and Surefire assertion failures.

#### Future Backlog Extensions

2. **`NpmBuildSystem`** *(Future Backlog Extension)*:
   * Deferred to the Future Backlog while the Cycles 5–9 Quarkus/Java CLI engine matures.
   * Resolves executable via an embedded fallback chain: checks `frontend/node/npm` (downloaded by `frontend-maven-plugin`) before searching system `PATH`.
   * Enforces headless, non-interactive execution flags: `npm test -- --watch=false --browsers=ChromeHeadless` (or `--watch=false --runInBand --ci` for Jest/Vitest), avoiding terminal hangs.
   * Executes type checks via `npx tsc --noEmit`.
   * Compacts npm and Vite/Webpack noise down to error codes (`TS2304`, `TS2322`) and failing assertions.

---

### Axis 2: Framework Conventions & Idioms SPI (`FrameworkConvention.java`)

```java
public interface BackendFrameworkConvention {
    int priority();
    boolean isApplicable(Path projectRoot);
    String getFrameworkName();
    String getPersonaInstructions();
    List<String> getBaselineInvariants();
    List<String> getTestExecutionFlags();
    List<String> getOpenApiExportFlags(Path targetDir);
}

public interface FrontendFrameworkConvention {
    int priority();
    boolean isApplicable(Path frontendRoot);
    String getFrameworkName();
    String getComponentGuidance();
    List<String> getBaselineInvariants();
    Path resolveSourceRoot(Path frontendRoot);
}
```

#### Planned Engine & Future Implementations

1. **`QuarkusConvention`** *(Cycle 5B — Locked)*:
   * Injects CDI scoping invariants (`@ApplicationScoped` vs `@RequestScoped`) and Vert.x reactive non-blocking loop rules.
   * Directs TDD tests to use `@QuarkusTest` and `@InjectMock`.
   * **Dev Services Container Suppressor**: Injects `-Dquarkus.devservices.enabled=false -Dquarkus.datasource.jdbc.url=jdbc:h2:mem:tdd_test;DB_CLOSE_DELAY=-1 -Dquarkus.datasource.db-kind=h2` during inner micro-TDD loops to prevent unexpected Docker container pulls and startup crashes.
   * **Error Prone Flags**: Injects Google Error Prone compiler flags transparently during `target-agent/` `test-compile` runs.
   * Exports OpenAPI schemas when contract sync runs (`Future Backlog`) by passing `-Dquarkus.smallrye-openapi.store-schema-file=true -Dquarkus.smallrye-openapi.store-schema-directory=target-agent/openapi`.

2. **`AngularConvention`** *(Deferred — Future Backlog)*:
   * *(Deferred)* Planned SPI provider parsing `angular.json` to resolve the true `sourceRoot` (e.g., `projects/<app>/src`) rather than assuming flat directories.
   * Enforces Standalone Components, Material Design 3 design tokens, and Angular Signals reactivity.
   * **Reactivity Bridge Invariant**: Enforces that generated OpenAPI client RxJS Observables are bridged using `toSignal(service.call(), { initialValue: null })` from `@angular/core/rxjs-interop`, forbidding raw `.subscribe()` calls in component controllers.
   * Mandates accompanying `*.stories.ts` files for reusable UI components.

---

## 3. Host Runtime, Workspace Sandboxing & Path Jails

The host layer is packaged as an independent CLI built on `quarkus-picocli`, configured for Ahead-of-Time (AOT) GraalVM compilation.

### Dynamic Workspace Auto-Detection
On invocation, `WorkspaceContextResolver` inspects `System.getProperty("user.dir")`:
1. **Workspace Root (`REPO_ROOT`)**: Discovered by traversing parent directories to locate the root `.git` directory, root `pom.xml`, or `build.gradle`.
2. **Subsystem Discovery**: Scans for frontend roots (`frontend/`, `ui/`, `src/main/webapp/`, or Angular workspace projects) and checks for package configurations.
3. **Target Build Isolation**: Ensures that all build executions write to `target-agent/` (Maven) or `build-agent/` (Gradle). Automatically adds `target-agent/` and `.cache-agent/` to the repository's `.git/info/exclude` to prevent dirtying `git status`.

### Sandboxing & Canonical Path Jail (`WorkspaceJailValidator` & `RepoPath`)
To prevent directory traversal, symbolic link exploits (CWE-59), or host corruption:
* All path inputs must resolve strictly within the active execution root (`activeWorkingRoot.toRealPath()`) and are modeled as strongly-typed `RepoPath` value objects:
  ```java
  public Path validateAndResolve(String untrustedPath) {
      if (untrustedPath == null || untrustedPath.isBlank()) {
          throw new SecurityException("Jailbreak attempt: path cannot be null or blank");
      }
      Path target = normalizedRoot.resolve(untrustedPath).normalize();
      // Ensure target and all ancestor directories do not escape or contain symlinks
      ...
      return target;
  }

  public RepoPath validateForWrite(String untrustedPath) {
      if (untrustedPath == null || untrustedPath.isBlank()) {
          throw new SecurityException("Jailbreak attempt: path cannot be null or blank");
      }
      Path resolved = validateAndResolve(untrustedPath);
      return RepoPath.of(resolved, activeWorkingRoot);
  }
  ```
* File write sinks (e.g. `writeAtomic`, `writeText`) strictly consume strongly-typed `RepoPath` instances.
* Explicitly forbids modifications to `.git/**`, global configurations (`~/.config/dev-agent/**`), or the CLI binary itself.
* Symlinks targeting or originating within repository paths immediately throw `SecurityException`.

### Tool Scoping via Dynamic Proxy (`ExecutionToolProxy`)
Prevents backend-only projects from receiving frontend LLM tools:
* If no frontend subsystem is detected in the workspace, frontend methods (`runFrontendTest`, `generateTypeScriptClient`) return a structural no-op message:
  `"System Context: Current project has no frontend subsystem. Focus strictly on backend source."`

---

## 4. Cognitive Orchestration & Universal Personas

Cognitive capabilities are managed by `quarkus-langchain4j`. System prompts contain **zero hardcoded framework keywords or project names**. All domain rules and architectural invariants are injected dynamically via template variables.

```java
// Universal Role 1: Principal System Planner
@RegisterAiService(modelName = "planner")
public interface FullStackPlannerAiService {
    @SystemMessage("""
        You are a Principal Software Architect.
        Analyze specifications, DTOs, schemas, and UI components.
        Generate a phased implementation DAG adhering to the project's architectural guidelines:
        {rulesContext}
        """)
    String draftPlan(@UserMessage String userStory, @V("rulesContext") String rulesContext);
}

// Universal Role 2: Invariant Gatekeeper
@RegisterAiService(modelName = "architect-gate")
public interface UniversalArchitectGatekeeperAiService {
    @SystemMessage("""
        You are the Architectural Invariant Gatekeeper.
        Evaluate the proposed plan or diff against the active project architectural decisions:
        {retrievedAdrs}
        Return ONLY valid JSON matching the GateVerdict schema.
        """)
    GateVerdict evaluate(@UserMessage String targetContent, @V("retrievedAdrs") String retrievedAdrs);

    @RegisterForReflection
    record GateVerdict(
        boolean approved,
        String summary,
        List<String> violations,
        List<String> recommendations
    ) {}
}

// Universal Role 3: Implementation Synthesizer
@RegisterAiService(
    modelName = "coder",
    tools = { CodeWorkspaceTools.class, ExecutionToolProxy.class }
)
public interface FullStackCodeSynthesizerAiService {
    @SystemMessage("""
        You are the Implementation Engineer.
        1. Write failing tests first (TDD) for backend or frontend layers.
        2. Apply precision modifications using 'patchFile' or 'addImports'. Never rewrite entire files.
        3. Synchronize API contracts when backend interfaces change.
        4. Validate changes using targeted test tools.
        """)
    String executeImplementationStep(@UserMessage String instruction);
}
```

### Pure-Java Lexical Retrieval Engine (BM25 RAG)
To avoid the GraalVM native JNI traps inherent in C++ ONNX runtimes, the primary local search engine is implemented in pure Java:
* **Dynamic ADR Discovery**: Scans `docs/adr/`, `doc/architecture/decisions/`, `docs/tech/architecture/adrs.md`, `.agents/rules/`, and `ADR.md`.
* **Inverted Index (BM25)**: Parses headers, code tags, and rule summaries into an in-memory lexical index.
* **Selective Retrieval**: Queries the index using the task prompt and touched file paths, retrieving the **top 3–5 matching ADRs** with zero external network requests and zero native C-library dependencies.
* **Token Optimization**: Cuts Gatekeeper prompt sizes by over $70\%$, dropping context token payloads from $\sim 15,000$ to under $3,000$ tokens per turn.

### Deterministic Decision Caching (`quarkus-cache`)
Audits performed at `temperature: 0.0` are purely deterministic functions of the code diff and active rule digests:
$$K_{\text{cache}} = \text{SHA-256}(\text{UnifiedDiff} + \text{RetrievedAdrsDigest})$$
* Gatekeeper evaluations are annotated with `@CacheResult(cacheName = "architect-verdicts")` backed by Caffeine.
* Repeated evaluations of identical patches or comment-only edits return cached verdicts in **0 ms** without consuming remote LLM tokens.

### Normalized Loop Circuit Breaker
Detects oscillatory self-healing loops ($A \rightarrow B \rightarrow A \rightarrow B$):
* **`ErrorSignatureExtractor`**: Normalizes compiler and linter traces by stripping absolute paths, timestamps, line numbers, and column offsets.
* **Circuit Breaker Logic**:
  * *Consecutive Repeat ($A \rightarrow A$)*: Injects an explicit warning into the sliding scratchpad memory.
  * *Oscillating Regression ($A \rightarrow B \rightarrow A \rightarrow B$)*: Invokes `git reset --hard` to rollback to the snapshot and forces a strategy pivot.
  * *Exhaustion (3 failures after pivot)*: Trips the circuit breaker, rolls back all workspace edits, and halts with exit code 1.

### Master Architectural Decision Record (ADR) Index

The system's cognitive evaluation and invariant gatekeeping enforce strict adherence to all 18 core ADRs ([docs/adr/index.md](docs/adr/index.md)):

| ADR ID | Title | Summary & Implementation Guardrails |
| :--- | :--- | :--- |
| **ADR-001** | Quarkus Picocli Native CLI | Ahead-of-Time native binary targeting sub-50ms cold boot via GraalVM/Mandrel. |
| **ADR-002** | Two-Axis SPI Extensibility | Independent SPIs for build systems (`BackendBuildSystem`) and framework conventions (`BackendFrameworkConvention`). |
| **ADR-003** | Workspace Path Jail | Canonical `toRealPath()` boundary containment and strongly-typed `RepoPath` value object. |
| **ADR-004** | Git Worktree Isolation | Dedicated worktrees under `.git/dev-agent-worktrees/<task-id>/` for non-blocking concurrency. |
| **ADR-005** | Pure-Java BM25 Retrieval | Zero-JNI lexical inverted index eliminating native C++ ONNX library failures. |
| **ADR-006** | Non-Locking State Sockets | Ephemeral `state.json` heartbeats avoiding H2 file lock deadlocks during telemetry reads. |
| **ADR-007** | Contract-Driven Sync *(Deferred — Future Backlog)* | Automated SmallRye OpenAPI spec extraction and TypeScript client code generation. |
| **ADR-008** | Context-Aware Secret Redaction | Strict redaction quarantine excluding raw source and test code, enforcing `SanitizedOutput`. |
| **ADR-009** | Cache & Circuit Breaker | Caffeine gatekeeper memoization and normalized error loop circuit breaker. |
| **ADR-010** | Embedded Vert.x Review GUI *(Deferred — Future Backlog)* | Embedded Vert.x HTTP review server on `:9999` with Storybook iframe integration. |
| **ADR-011** | Hierarchical Memory Invariants | 3-tier memory store: Tier 1 immutable pinned system invariants, Tier 2 ephemeral task turns with atomic tool request/execution eviction, Tier 3 long-term knowledge. |
| **ADR-012** | Panache Entity Encapsulation | Panache entities quarantined to `entity` package; external services consume immutable `TaskRun`/`StepAudit` domain models via `TaskPersistenceService`. |
| **ADR-013** | Global Project ID Host Isolation | Multi-tenant isolation using RFC 4122 UUIDv3 coordinates derived from remote URLs or local paths with host isolation and credential scrubbing. |
| **ADR-014** | Boundary Transfer vs. Domain Models | Strictly separates external boundary/transfer representations (REST/GraphQL DTOs, JPA entities, filesystem/process/CLI payloads) from immutable `model` records via boundary gateways and ArchUnit rules. |
| **ADR-015** | Separation of Concerns (Pragmatic SOLID & CUPID) | Elevates Separation of Concerns and cohesive single-purpose design to top priority, prohibiting catch-all `*Helper`/`*Support` classes while applying other SOLID/CUPID rules pragmatically. |
| **ADR-016** | Typed UI Events & Lazy TUI | Emits immutable UI events (`TokenDeltaEvent`, `ToolStartedEvent`, `DiffApprovalEvent`, `DiagnosticEvent`, `CostUpdatedEvent`) while lazy-initializing JLine 3 only for interactive sessions. |
| **ADR-017** | Unified Retrospective Learning Loop | Tracks internal + external remediation deltas from `first_candidate_sha`, skips clean runs at `$0.00`, writes `.agents/lessons/` + `status: proposed` `.agents/rules/learned/`, and persists `lesson_retrospectives`. |
| **ADR-018** | Zero-Binary Pre-Commit & OSV Gate | In-process secret/entropy scanner + `OSV.dev` (`/v1/querybatch`) dependency check on `pom.xml` changes without external CLI scanners. |

---

## 5. Contract-Driven Full-Stack Synchronization *(Deferred — Future Backlog)*

The contract synchronization engine (`ADR-007`) is deferred to the Future Backlog until the Quarkus/Java CLI engine (Cycles 5–9) matures; when enabled for multi-stack projects, it bridges backend API models with frontend web clients:

```yaml
agent:
  contract:
    enabled: true
    spec:
      strategy: quarkus # 'quarkus', 'plugin', 'live-url', 'custom'
      output-file: "target-agent/openapi/openapi.yaml"
    client:
      tool: openapi-generator # 'openapi-generator', 'orval', 'npm-script', 'custom'
      target-dir: "frontend/src/app/core/api/generated"
      generator: typescript-angular
      additional-properties:
        ngVersion: "18.0.0"
        standalone: "true"
        providedInRoot: "true"
        serviceSuffix: "Service"
        stringEnums: "true"
```

```
Backend Implementation (Quarkus REST/Panache)
                        │
                        ▼
┌────────────────────────────────────────────────────────────────────────┐
│ 1. Backend Spec Extraction (ContractSyncTool)                          │
│    • Injects SmallRye flags during compilation                         │
│    • Multi-module reactor safe: -pl <app-module> -am                   │
│    • Emits target-agent/openapi/openapi.yaml                           │
└───────────────────────┬────────────────────────────────────────────────┘
                        │
                        ▼
┌────────────────────────────────────────────────────────────────────────┐
│ 2. Client Code Generation                                              │
│    • Outputs strictly to isolated subfolder: .../api/generated/        │
│    • Preserves custom barrel exports, interceptors, and hand code      │
│    • Honors .openapi-generator-ignore                                  │
└───────────────────────┬────────────────────────────────────────────────┘
                        │
                        ▼
┌────────────────────────────────────────────────────────────────────────┐
│ 3. Frontend TDD Loop (Signals & Standalone Components)                 │
│    • Converts RxJS Observables to Signals via toSignal()               │
│    • Validates with tsc --noEmit and targeted Jest/Vitest specs         │
└────────────────────────────────────────────────────────────────────────┘
```

### Safety & Blast Radius Governance
1. **Isolated Output Directory**: Generated code writes strictly to `.../core/api/generated/`. It never overwrites the parent directory, preserving manually authored HTTP interceptors, error bridges, or index files.
2. **Diff Noise Suppression**: If a codegen run updates file timestamps without changing schema definitions, the tool executes `git checkout --` on unmodified content, preventing Git diff pollution.

---

## 6. Isolation, Multi-Tenant State & Process Topology

To support uninterrupted developer workflows, the Dev-Agent decouples execution from the user's active workspace and prevents multi-process database deadlocks.

```
Main Workspace (Branch: main)             Isolated Worktree (Branch: feature/US-042-user-auth)
┌───────────────────────────────┐         ┌──────────────────────────────────────┐
│ Developer edits in IDE        │         │ Background Worker (PID: 49120)       │
│                               │         │                                      │
│ Runs: dev-agent status        │         │ 1. Executes Full-Stack TDD Loop      │
│ Reads: state.json (0ms lock)  │ ◄────── │ 2. Emits state.json Heartbeat        │
│ No DB lock collision!         │         │ 3. Commits to feature/US-042-user-auth│
└───────────────────────────────┘         └──────────────────────────────────────┘
```

### Git Worktree Lifecycle Engine (`GitWorktreeService`)
* **Worktree Allocation**: Isolated runs create a dedicated working directory under `.git/dev-agent-worktrees/<task-id>/` checked out to branch `feature/{task-id}-{story-slug}` and bind the worktree root via `WorktreeExecutionContext` (`ScopedValue<Path>`), overriding `WorkspaceContextResolver.resolveExecutionRoot()` while preserving `resolveRepoRoot()`.
* **Build Cache Exclusion (`GitExcludeManager`)**: Automatically registers configured build slice directories (e.g., `target-agent/`) inside `.git/info/exclude` without mutating tracked `.gitignore` files.
* **Automatic Working-Tree Hydration**: If the developer has uncommitted changes in their IDE, the agent creates an ephemeral stash (`git stash create`) and applies it inside the newly allocated worktree (`auto-stash-uncommitted`), capturing in-progress work without altering the primary workspace index.
* **Branch Preservation Policy**: `dev-agent abort <task-id>` terminates active worker PIDs, unlinks the worktree directory, and preserves the `feature/{task-id}-...` branch by default unless `--delete-branch` is explicitly passed.
* **Dependency Isolation & Zero-Symlink Module Resolution**: Symlinks between worktrees and primary `node_modules` are strictly skipped to prevent mutation leaks, IDE watcher recursion, and Windows privilege issues. The agent injects `NODE_PATH=<root>/node_modules` and prepends `<root>/node_modules/.bin` to `PATH`, while slicing all tool caches to `target-agent/` (e.g. configuring `cacheDir: 'target-agent/.vite-cache'` in Vite configuration, `--cacheDirectory target-agent/.jest-cache`). The primary workspace `node_modules` remains strictly read-only.

### Non-Locking Ephemeral State Sockets (`state.json` & `StateSocketService`)
To avoid H2 MVStore database lock crashes (`Database may be already in use`) when running status queries while a background worker is compiling:
1. Active background workers write an atomic JSON heartbeat file into their worktree:
   `.git/dev-agent-worktrees/<task-id>/state.json` (written via temp file + `ATOMIC_MOVE` with `SecretRedactionFilter` on `lastMessage` and `branch`) containing `taskId`, `projectId`, `status`, `phase`, `tokens`, `cost`, `pid`, `pidStartedAt`, `branch`, `worktreePath`, `startedAt`, `updatedAt`, and `lastMessage`.
2. CLI read commands (`dev-agent status`, `dev-agent logs`) read these JSON heartbeats and `worker.log` (streamed in bounded 8 KB redacted chunks) / `.agents/runs/<task-id>.md` directly without accessing persistence packages (`AgentArchitectureTest.statusAndLogsCommandsMustNotAccessPersistenceOrJpa`); full runtime suppression of Quarkus eager Hibernate/H2 initialization is deferred to Cycle 6 native hardening (`ADR-001`, `ADR-006`).
3. Central H2 database writes (`~/.config/dev-agent/data/agent.mv.db`) occur strictly at major phase boundaries and task completion, fully namespaced by `project_id`, with `StateSyncService` mirroring phase transitions into `state.json` and `WorkerCommand` preserving prior `baseCommit`/`checkpointStash` fields on update.
4. Detached execution spawns OS background processes via `DetachedWorkerLauncher` inside the task's isolated worktree invoking the hidden `worker` subcommand, closing stdin immediately and redirecting stdout/stderr to `.git/dev-agent-worktrees/<task-id>/worker.log`.
5. Native desktop notifications (`DesktopAlertService`) alert developers asynchronously on terminal task outcomes (`notify-send`, `osascript`, or Windows PowerShell Toast) with secret-scrubbed summaries.

### Concurrency & Host Resource Guardrails (`LocalWorkerLimiter`)
* **Single-Invocation Worker Gate**: Enforces a per-CLI-invocation in-memory `Semaphore` (`LocalWorkerLimiter.PermitGate`, primarily `executeBatch`) bounded by `agent.max-concurrent-workers` in `.agents/dev-agent.yaml` (default **2**). Overflowing tasks within that invocation write `TaskStatus.QUEUED` to `state.json` until a permit opens; independent shell CLI invocations remain separate OS processes.
* **Surefire Heap Slicing**: Inner Maven test forks are bounded with `-Xmx512m -XX:+TieredCompilation -XX:TieredStopAtLevel=1`, preventing workstation memory exhaustion.

### Subprocess Lifetime & Timeout Governance (`SubprocessExecutor` & `BoundedOverflowBuffer`)
All external process forks (`git`, `mvnw`, `npm`, etc.) are centralized through `SubprocessExecutor` to prevent OS pipe deadlocks, process leaks, and silent hanging:
* **Mandatory Timeout Enforcement**: Every execution requires an explicit timeout duration. Upon timeout expiration or thread interruption, `destroyForcibly()` is called immediately on the process tree, and thread interrupt flags are preserved.
* **Virtual Thread Non-Blocking Draining**: Standard output and standard error are consumed concurrently on dedicated virtual threads using non-blocking stream draining.
* **2-Tier Bounded Buffering (`BoundedOverflowBuffer`)**: Output is buffered in memory up to 1 MB. If output exceeds 1 MB, it automatically overflows to a secure POSIX-permissioned disk temporary file up to 10 MB. Any further excess is safely truncated, protecting workstation RAM from runaway log loops.
* **Explicit Stdin Closure**: Stdin is closed immediately after process start, preventing interactive CLI prompts from hanging non-interactive agent workers indefinitely.

### Exhaustive Crash Recovery & Physical Worktree Inspection (`CrashRecoveryDetector`)
When resuming interrupted background sessions:
* `CrashRecoveryDetector` evaluates the complete candidate queue via `findAllResumableTasks` rather than only checking the queue head.
* Tasks are considered resumable strictly if:
  1. The task status is non-terminal (not `COMPLETED`, `FAILED`, or `ABORTED`).
  2. The registered process ID (`pid`) is null or dead on the host operating system (`pid == null || ProcessHandle.of(pid).isEmpty()`).
  3. The task's dedicated Git worktree directory (`.git/dev-agent-worktrees/<taskId>`) physically exists on disk.
* Stale tasks with missing physical directories or alive PIDs are safely quarantined from resurrection.

### Panache Entity Encapsulation, Retrospective Learning Schema & H2 Tuning
To protect architectural boundaries and ensure thread-safe multi-tenant persistence:
* Panache entities (`TaskRunEntity`, `StepAuditEntity`, `MetricLogEntity`, and Cycle 5B's `LessonRetrospectiveEntity` / Cycle 6's `StepAuditPayloadEntity`) are strictly quarantined inside `guru.thomasweber.devagent.entity` (`ADR-012`).
* External services in `cli`, `workspace`, `cognitive`, or `remote` consume decoupled immutable domain models (`TaskRun`, `StepAudit`, `MetricLog`, `LessonRetrospective`) mapped through `TaskPersistenceService`.
* `MetricLogEntity` tags cognitive spend by `cognitive_phase` (`PLANNING`, `GATEKEEPER`, `CODER`, `REMEDIATION`, `RETROSPECTIVE`, `SECURITY`) cleanly isolating retrospective learning and review spend.
* **Cycle 6 H2 MVStore Tuning:** Central H2 storage inside `~/.config/dev-agent/data/agent.mv.db` sets `RETENTION_TIME=0`, `MAX_LENGTH_INPLACE_LOB=4096`, `MAX_COMPACT_TIME=50`, compresses large audit payloads via `StepAuditPayloadEntity` (LZ4/GZIP), and runs compaction above `100 MB` alongside `dev-agent doctor [--fix]` (`> 7`-day tombstoning + `SHUTDOWN COMPACT`).
* **Tier-1 Desktop Alerts (`DesktopAlertService`):** Sends non-blocking secret-scrubbed completion alerts across `Linux` (`notify-send`), `macOS` (`osascript`), and `WSL2` (`WSL_DISTRO_NAME` bridged Windows PowerShell Toast); native Win32 packaging is deferred to the Future Backlog.

### Context-Aware Secret Redaction & `SanitizedOutput` Quarantine
To prevent corrupting binary base64 fixtures, Content-Addressable Storage (CAS) digests, or test assertions (e.g., `assertEquals("Basic dXNlcjpwYXNz", header)`), secret scrubbing is strictly quarantined:
* **Never applied** to raw Java/TypeScript source code or test files.
* **Strictly applied** to tool outputs before writing to H2 entities, HTTP Authorization headers sent to remote APIs, and exported Markdown runbook metadata.
* Persistence sinks and audit entities consume the strongly-typed `SanitizedOutput` domain value object (REM-02 / CWE-312), preventing raw, un-scrubbed strings from being written to persistence sinks at compile time. `StepAuditEntity` enforces this by exposing setters (`setSanitizedInput`, `setOutputSummary`) accepting strictly `SanitizedOutput` value objects, isolating credential scrub boundaries at compile time.

---

## 7. Declarative Configuration Cascade & User Overrides

Configuration resolves across five tiers, allowing zero-boilerplate defaults for standard repositories while supporting deep overrides for complex monorepos:

```
[1. Picocli CLI Flags]       (--offline, --max-retries=5, --yes, --gui, --dir)
         │
         ▼
[2. Environment Variables]   (GEMINI_API_KEY, AGENT_MAX_CONCURRENT_WORKERS)
         │
         ▼
[3. Project Configuration]   (.agents/dev-agent.yaml & .agents/config.json)
         │
         ▼
[4. User Global Scope]       (~/.config/dev-agent/settings.json)
         │
         ▼
[5. Classpath Defaults]      (Convention over Configuration)
```

### Complete Schema Specification (`.agents/dev-agent.yaml`)

```yaml
# ==============================================================================
# Quarkus Dev-Agent Declarative Configuration (.agents/dev-agent.yaml)
# Pre-populated via auto-detection on `dev-agent init`.
# ==============================================================================

agent:
  max-concurrent-workers: 2 # Per-CLI-invocation worker concurrency gate

  # 1. Project & Workspace Roots
  workspace:
    # backend-root: "."
    # frontend-root: "frontend"
    # active-backend-module: "repo-app"

  # 2. Build Tooling & Test Slicing
  build:
    backend:
      # executable: "./mvnw"
      # extra-args: ["-Pfast"]
      dev-services:
        enabled: false # Enforces in-memory/mock beans for fast inner TDD
      target-dir: "target-agent"
    frontend:
      # executable: "npm"
      # custom-test-command: "npm test -- --watch=false <specPath>"
      # custom-type-check-command: "npx tsc --noEmit"

  # 3. Contract Synchronization (OpenAPI -> TypeScript — Future Backlog)
  contract:
    enabled: false # Deferred to Future Backlog alongside Frontend SPIs (ADR-007)
    spec:
      strategy: quarkus # 'quarkus', 'plugin', 'live-url', 'custom'
      output-file: "target-agent/openapi/openapi.yaml"
    client:
      tool: openapi-generator # 'openapi-generator', 'orval', 'npm-script', 'custom'
      target-dir: "frontend/src/app/core/api/generated"
      generator: typescript-angular
      additional-properties:
        ngVersion: "18.0.0"
        standalone: "true"
        providedInRoot: "true"
        serviceSuffix: "Service"
        stringEnums: "true"

  # 4. Cognitive Model Routing & Dynamic Prompts
  models:
    planner:
      provider: "gemini"
      model-name: "gemini-1.5-pro"
      temperature: 0.2
    gatekeeper:
      provider: "gemini"
      model-name: "gemini-1.5-flash"
      temperature: 0.0
    coder:
      provider: "anthropic"
      model-name: "claude-3-5-sonnet"
      temperature: 0.1
    fallback: # Deferred to Future Backlog (--offline Ollama failover)
      provider: "ollama"
      endpoint: "http://localhost:11434"
      model-name: "qwen2.5-coder:7b"

  # 5. Knowledge Ingestion & ADR Lexical Retrieval
  knowledge:
    rules-paths:
      - ".agents/rules/**/*.md"
      - "docs/adr/*.md"
    retrieval:
      engine: "bm25" # Pure Java native-safe search
      max-adrs-per-prompt: 4
      min-relevance-score: 0.65

  # 6. Git Isolation & Worktree Placement
  isolation:
    use-worktrees: true
    branch-template: "feature/{task-id}-{story-slug}"
    auto-stash-uncommitted: true
    auto-prune-on-complete: true

  # 7. Remote Delivery & Quality Gates
  delivery:
    github:
      target-branch: "main"
      draft: true
      labels: ["dev-agent", "automated-pr"]
      api-base-url: "https://api.github.com"
    ci:
      enabled: true
      timeout: "20m"
      poll-interval: "20s"
      job-filter-regex: "^(build|unit-tests|lint).*"
    sonar:
      enabled: false
      project-key: "my-org_my-project"
      host-url: "https://sonarcloud.io"
    coderabbit:
      enabled: true
      max-bot-turns: 2 # Prevents infinite bot-to-bot arguments

  # 8. Financial Ceilings & Loop Guardrails
  budget:
    max-task-cost-usd: 2.00
    max-task-tokens: 250000
    max-self-healing-retries: 3
    on-limit-exceeded: "rollback"

  # 9. Local Web Review GUI (--gui — Future Backlog, ADR-010)
  gui:
    port: 9999
    bind-address: "127.0.0.1"
    auto-open-browser: true
    storybook:
      enabled: true
      url: "http://localhost:6006"

  # 10. Desktop Notifications (Linux, macOS, WSL2 Toast Bridge)
  notifications:
    desktop-enabled: true
    on-success: true
    on-failure: true

  # 11. Opt-In Per-Session Logging & Redacted Diagnostics
  logging:
    enabled: false                    # Silent OFF by default; overridden to true by any -v flag
    level: WARN                       # WARN (-v) | INFO (-vv) | DEBUG (-vvv) | ALL (-vvvv)
    file-enabled: true                # Default sink: isolated per-session log file
    console-enabled: false            # Optional stderr mirroring (stdout stays strictly clean)
    dir: "~/.config/dev-agent/logs"   # Per-session log directory
    max-files: 50                     # Bounded session log retention

  # 12. Zero-Binary Pre-Commit Security & Retrospective Learning (Cycle 5B, ADR-017/ADR-018)
  pre-commit:
    secret-scan:
      enabled: true                   # In-process regex + Shannon entropy check
    osv:
      enabled: true                   # In-process OSV.dev (/v1/querybatch) audit on pom.xml diffs
  learning:
    enabled: true                     # Captures deltas between first_candidate_sha and final_commit_sha
    lessons-dir: ".agents/lessons"
    learned-rules-dir: ".agents/rules/learned"
    clean-run-fast-skip: true         # Skip conductPostMortem at $0.00 when zero review/remote turns occurred

  # 13. Hermetic Rule & Template Evals (Cycle 7)
  evals:
    scenarios-dir: ".agents/evals"
```

---

## 8. Remote Quality Gates & Automated Remediation

The remote delivery engine bridges verified local worktrees with GitHub Actions, SonarCloud, and CodeRabbit review bots.

```
Push Feature Branch ─────────────► Open GitHub Draft PR (draft: true)
                                                  │
                                                  ▼
Poll Remote CI & SonarCloud      ◄── Auto-Patch Quality Gate Issues
                                                  │
                                                  ▼
Promote PR to Ready for Review   ──► Ingest & Triage CodeRabbit Bot Comments
```

### 1. GitHub Draft PR Lifecycle & GraphQL Promotion
* Pushes the isolated feature branch to `origin/feature/<task-id>`.
* Opens a Pull Request in **Draft** state (`draft: true`) via declarative REST clients.
* When all remote CI check-runs pass and SonarCloud reports `OK`, promotes the PR to **"Ready for Review"** using a GraphQL mutation:
  ```graphql
  mutation MarkPrReady($pullRequestId: ID!) {
    markPullRequestReadyForReview(input: {pullRequestId: $pullRequestId}) {
      pullRequest { isDraft }
    }
  }
  ```

### 2. Autonomous CI & SonarCloud Remediation
* **Remote CI Failure Loop**: Downloads failing GitHub Actions check-run logs (stripping `Authorization` headers across `302` redirects in `RemoteClientFactory`), passes them through `RemoteLogSanitizer` (`SecretRedactionFilter` + `MavenOutputParser`), guards against oscillatory loops via `LoopCircuitBreaker`, synthesizes fixes via `RemoteRemediationAiService` (`CodeWorkspaceTools` + `BackendBuildTool`), verifies locally (`BackendBuildService` + `ArchitectGatekeeper`), commits, and pushes up to `budget.max-self-healing-retries` (default 3) turns.
* **SonarCloud Auto-Patching**: If SonarCloud returns `ERROR`, queries `/api/issues/search`, extracts rule violations (e.g., `java:S1144`), applies local fixes, verifies locally, and pushes commits matching `fix(sonar): resolve <rule-id>`.

### 3. CodeRabbit Review Triage & GraphQL Thread Resolution
* **3-Way Action Classification**:
  1. `ACCEPT_AND_FIX`: Applies code modification, runs local tests, pushes a commit, and marks the thread resolved.
  2. `REBUT_WITH_ADR`: Formulates a technical rebuttal citing the project's specific ADR (e.g., defending a zero-copy buffer pattern required by performance invariants).
  3. `DISMISS`: Dismisses stylistic nitpicks or invalid recommendations with an explanation.
* **Outdated Diff Resynchronization**: Resolves comment threads via **GraphQL Node IDs** (`resolveReviewThread(input: {threadId: $threadId})`), preventing HTTP 422 errors caused by shifting line numbers after fix commits are pushed.
* **Bot Ping-Pong Breaker**: Caps bot-to-bot conversational replies at **2 turns**.
* **Human Developer Override**: If any reply in a thread originates from a non-bot user, automated triage immediately halts and defers unconditionally to the human developer.

---

## 9. Local Web Review GUI (`--gui`) & Storybook Preview *(Deferred — Future Backlog)*

Deferred to the Future Backlog (`ADR-010`) so Cycles 5–9 focus on a lean CLI binary and Cycle 7's lazy `JLine 3` TUI (`ADR-016`); when implemented, running `--gui` starts an embedded Vert.x HTTP server on `http://localhost:9999` in under `20 ms`.

```
CLI Execution: $ dev-agent feature "Add Auth Health Check" --gui
                               │
                               ▼
 1. Local TDD phases complete in isolated worktree
 2. WebReviewServer boots on http://localhost:9999 (< 20 ms)
 3. Launches default browser; awaits decision via CompletableFuture
                               │
                               ▼
 ┌────────────────────────────────────────────────────────┐
 │ Local Review Dashboard (http://localhost:9999)         │
 │  • Phased Implementation Plan DAG                      │
 │  • Side-by-Side Syntax Highlighted Diffs (diff2html)   │
 │  • Embedded Storybook Preview <iframe> (localhost:6006)│
 │  • Real-Time Spend ($) and Token Telemetry Tracker     │
 │  • [Approve Step]   [Request Changes]   [Abort Task]   │
 └─────────────────────────────┬──────────────────────────┘
                               │ User clicks [Approve Step]
                               ▼
 POST /api/review/decision { approved: true }
 Server releases CompletableFuture; shuts down; CLI proceeds to commit/push
```

* **Zero-CDN Native Assets**: CSS and JavaScript assets (`diff2html.min.js`, dark-first Carbon/Cyan themes) are bundled directly inside the native executable under `src/main/resources/web-ui/`.
* **Visual Component Verification**: Embeds an `<iframe>` pointing to the local Storybook development server (`http://localhost:6006`) so engineers can interact with newly generated Angular/React components before approving the patch.

---

## 10. Verification, ArchUnit Governance & Implementation Roadmap

### ArchUnit Architecture Governance Rules
To prevent GraalVM native binary crashes, maintain strict domain encapsulation, and avoid transaction deadlock traps:

```java
@AnalyzeClasses(packages = "guru.thomasweber.devagent")
public class AgentArchitectureTest {

    @ArchTest
    public static final ArchRule toolsMustBeApplicationScoped =
        methods()
            .that().areAnnotatedWith(Tool.class)
            .should().beDeclaredInClassesThat().areAnnotatedWith(ApplicationScoped.class)
            .allowEmptyShould(true);

    @ArchTest
    public static final ArchRule recordsAndEntitiesMustRegisterReflection =
        classes()
            .that().resideInAnyPackage("..model..", "..entity..", "..remote..", "..gui..")
            .and().areTopLevelClasses()
            .and().areNotInterfaces()
            .and().haveSimpleNameNotEndingWith("Test")
            .and().haveSimpleNameNotEndingWith("IT")
            .should().beAnnotatedWith(RegisterForReflection.class);

    @ArchTest
    public static final ArchRule entitiesMustNotBeAccessedOutsideTheirPackage =
        classes()
            .that().areAnnotatedWith(jakarta.persistence.Entity.class)
            .should().onlyBeAccessed().byClassesThat().resideInAPackage("guru.thomasweber.devagent.entity..");

    @ArchTest
    public static final ArchRule testMethodsMustNotBeAnnotatedWithTransactional =
        methods()
            .that().areAnnotatedWith(org.junit.jupiter.api.Test.class)
            .or().areAnnotatedWith(org.junit.jupiter.api.BeforeEach.class)
            .or().areAnnotatedWith(org.junit.jupiter.api.AfterEach.class)
            .should().notBeAnnotatedWith(jakarta.transaction.Transactional.class);

    @ArchTest
    public static final ArchRule testClassesMustNotBeAnnotatedWithTransactional =
        classes()
            .that().haveSimpleNameEndingWith("Test")
            .or().haveSimpleNameEndingWith("IT")
            .should().notBeAnnotatedWith(jakarta.transaction.Transactional.class);

    @ArchTest
    public static final ArchRule statusAndLogsCommandsMustNotAccessPersistenceOrJpa =
        noClasses()
            .that().areAssignableTo(StatusCommand.class)
            .or().areAssignableTo(LogsCommand.class)
            .or().areAssignableTo(MetricsCommand.class)
            .should().dependOnClassesThat().resideInAnyPackage(
                "guru.thomasweber.devagent.entity..",
                "guru.thomasweber.devagent.remote..",
                "jakarta.persistence..",
                "javax.sql.."
            );
}
```

### Retrospective Remediation Learnings & Engineering Guardrails

Following systematic reviews across Cycle 1 and Cycle 2, all 10 high-priority architectural and security remediations have been implemented and codified:

| Priority | Task ID | Core Focus & Guardrail | Resolution Vehicle |
|:---:|:---:|:---|:---|
| **P1** | **REM-01** | Physical Symlink & Canonical Path Jail (CWE-59) | Strongly-typed `RepoPath` value object & canonical symlink validation |
| **P2** | **REM-02** | Universal Credential Scrubbing Quarantine (CWE-312) | Strongly-typed `SanitizedOutput` domain value object for audit sinks |
| **P3** | **REM-03** | Regex Sanitization Bounds & Length Flexibility | Bounded regexes, word boundaries, quoted space handling |
| **P4** | **REM-04** | 3-Tier Hierarchical Memory Turn Invariants | Atomic tool eviction, Tier 1 system consolidation (ADR-011) |
| **P5** | **REM-05** | Panache Entity Encapsulation & Domain Decoupling | Entity package isolation, immutable `TaskRun`/`StepAudit`, ADR-012 |
| **P6** | **REM-06** | Global Project ID Host Isolation & UUIDv3 | Deterministic RFC 4122 UUIDv3 coordinate hashing, ADR-013 |
| **P7** | **REM-07** | Exhaustive Crash Recovery & Worktree Health Inspection | Complete queue evaluation `findAllResumableTasks`, physical worktree check |
| **P8** | **REM-08** | Subprocess Lifetime & Timeout Governance | Centralized `SubprocessExecutor`, 2-tier `BoundedOverflowBuffer` (1 MB RAM -> 10 MB Disk) |
| **P9** | **REM-09** | Two-Phase Test Execution & JaCoCo Isolation | Failsafe for `*IT.java` (`<quarkus.jacoco.enabled>false`), Surefire for pure unit test coverage |
| **P10** | **REM-10** | Programmatic Test Transaction Scope Protocol | Prohibit `@Transactional` on test methods, use `QuarkusTransaction.requiringNew()`, ArchUnit rule |

### Quality Goals & Verification SLA

* **Line Coverage Gate:** Overall repository line coverage MUST satisfy $\ge 95.0\%$.
* **Condition / Branch Coverage Gate:** Overall repository branch/condition coverage MUST satisfy $\ge 90.0\%$.
* **Fast Local Feedback SLA:** Fast unit and ArchUnit tests execute in $<15\text{ s}$ via `./mvnw test -Dtest=*Test`.
* **Spotless-First Development Protocol:** Whenever writing or modifying Java code, developers and autonomous agents MUST run `./mvnw spotless:apply` before any other Maven goal to eliminate formatting build failures.
* **Cold Boot Latency:** Native GraalVM Mandrel CLI cold boot $<50\text{ ms}$; JVM cold boot $<800\text{ ms}$.

### Evolutionary Walking Skeleton Roadmap

| Cycle | Primary Milestone | Strategic Deliverables | Validation SLA / Status |
| :--- | :--- | :--- | :--- |
| **Cycle 1** | **Standalone Maven Walking Skeleton** | Standalone repo, Maven build SPI (`MavenBuildSystem`, `MavenOutputParser`, `BackendBuildTool`), workspace auto-detection, canonical path jail, secret scrubber, transactional Git rollback. | **DONE** |
| **Cycle 2** | **Multi-Tenant State & Memory Hardening** | Central H2 database (`~/.config/dev-agent/`), deterministic `ProjectId` isolation, Markdown projection sync, 3-tier memory store, context-aware secret scrubbing. | **DONE** |
| **Cycle 3** | **Pure-Java Lexical RAG & Caching** | Dynamic ADR discovery, pure-Java BM25 search, Caffeine gatekeeper cache (`@CacheResult`), normalized error loop circuit breaker. | **DONE** |
| **Cycle 4** | **Async Isolation & Detached Workers** | Dedicated Git worktrees, Maven build target slicing (`target-agent/`), non-locking `state.json` heartbeats, single-invocation worker concurrency gate (default 2), detached `worker`, `abort`/`status`/`logs`, desktop alerts (`FeatureCommand`/`WorkerCommand` cognitive loop wiring deferred cleanly). | **DONE** ([Cycle 4 Plan](docs/plans/cycle-4-implementation-plan.md)) |
| **Cycle 4.5** | **Opt-In Per-Session Logging & Redacted Diagnostics** | Silent-by-default logging (`min-level=ALL`, runtime `OFF`), 4-tier inheritable `-v`..`-vvvv` verbosity scoping (`dev-agent` vs 3rd-party levels), opt-in `agent.logging` YAML schema, per-session default log files under `~/.config/dev-agent/logs/`, `SecretRedactionFilter` formatter quarantine, and detached worker verbosity propagation. | **DONE** ([Cycle 4.5 Plan](docs/plans/cycle-4.5-logging-plan.md)) |
| **Cycle 5A** | **Remote Quality Gates & Automated Review** | Automatic Draft PR lifecycle (`DraftPullRequestService`), declarative `@RegisterRestClient` GitHub/SonarCloud clients (`RemoteClientFactory`), jailed `CodeWorkspaceTools` (`RepoPath`), remote Maven CI self-healing (`RemoteCiHealingService`), SonarCloud auto-patcher (`SonarCloudRemediationService`), CodeRabbit 3-way triage (`CodeRabbitTriageService`), `VerifiedBranchPublisher`, and `RemoteDeliveryOrchestrator`. | **DONE** ([Cycle 5A Plan](docs/plans/cycle-5-implementation-plan.md)) |
| **Cycle 5B** | **Cognitive Loop Wiring, Quick Wins & Learning Loop** | Cognitive loop wiring (`FeatureCommand`/`WorkerCommand`/`PlanCommand`), `QuarkusConvention` (`-Dquarkus.devservices.enabled=false` + Error Prone flags), zero-binary secret/entropy + `OSV.dev` pre-commit gate, typed UI events (`TokenDeltaEvent`, `ToolStartedEvent`, `DiffApprovalEvent`, `DiagnosticEvent`, `CostUpdatedEvent`), and unified `conductPostMortem` learning loop (`first_candidate_sha`, `$0.00` clean-run skip, `.agents/lessons/`, `status: proposed` `.agents/rules/learned/`, `lesson_retrospectives` H2 schema, `RETROSPECTIVE` cost phase). | **Next (Locked)** ([Cycle 5B Plan](docs/plans/cycle-5b-cognitive-and-learning-plan.md)) |
| **Cycle 6** | **Native Hardening, Operational Hygiene & Quarkus v1.0** | Sub-50 ms GraalVM/Mandrel AOT native binary (`~/.local/bin/dev-agent`) bundling `harness-templates/**`, `$2.00` / `250k` hard spend stops, H2 MVStore tuning (`RETENTION_TIME=0`, `MAX_LENGTH_INPLACE_LOB=4096`, `MAX_COMPACT_TIME=50`, `StepAuditPayloadEntity` compression), and `dev-agent doctor [--fix]`. | **v1.0 Release (Locked)** ([Cycle 6 Plan](docs/plans/cycle-6-native-v1-plan.md)) |
| **Cycle 7** | **Interactive JLine 3 TUI, Learning Telemetry & Rule Eval** | `dev-agent metrics [--learning]` (first-pass green rate, Rule Rot, Failure Hotspot Matrix), `dev-agent eval [--compare]` (`.agents/evals/`), and lazy-initialized JLine 3 TUI (`Shift+Tab`, `[y/a/n/e]` inline diffs, `/undo`, `/` + `@` autocomplete, sticky footer). | **Planned** ([Cycles 7–9 Plan](docs/plans/cycles-7-to-9-roadmap-plan.md)) |
| **Cycle 8** | **Deterministic Quarkus Invariants & AST Java Editing** | Bundled Quarkus/CDI ArchUnit rule pack (`<2 s` bytecode gate on `target-agent/classes`) and pure-Java `JavaParser` structural editing tools (`addImport`, `addMethod`, `replaceMethod`, `organizeImports`). | **Planned** ([Cycles 7–9 Plan](docs/plans/cycles-7-to-9-roadmap-plan.md)) |
| **Cycle 9** | **Security Gate, PITest Mutation & MCP Server Facade** | Context-triggered `SecurityEngineerAiService.auditDiff(...)` (2-turn cap + HTTP 401/403/404 negative tests), scoped PITest mutation gate (`-DtargetClasses`/`-DtargetTests`), and `dev-agent mcp-serve` stdio MCP server facade. | **Planned** ([Cycles 7–9 Plan](docs/plans/cycles-7-to-9-roadmap-plan.md)) |
| *Future* | *Multi-Stack, Offline & GUI Extensions* | Frontend Subsystem (`NpmBuildSystem`, `AngularFrameworkConvention`, `OpenAPI -> TypeScript` codegen, `ChromeHeadless`, Storybook), offline Ollama failover (`--offline`), embedded Vert.x Web Review UI (`:9999`, `--gui`), and Windows native Mandrel CI graduation (`@Tag("os-matrix")`). | *Backlog* ([Cycles 7–9 Plan](docs/plans/cycles-7-to-9-roadmap-plan.md)) |