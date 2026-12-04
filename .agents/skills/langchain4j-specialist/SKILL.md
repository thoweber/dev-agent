---
name: langchain4j-specialist
description: Designs and implements Quarkus-LangChain4j AiServices, prompt templates, pure-Java lexical BM25 retrieval, and Caffeine deterministic gatekeeper caching for dev-agent.
---

# LangChain4j & Cognitive Specialist Skill (`langchain4j-specialist`)

This skill governs the cognitive orchestration layer, model routing, system prompt templating, pure-Java lexical retrieval, and deterministic decision caching in **dev-agent**. All cognitive services and memory implementations must adhere to [01-architecture-invariants.md](../../rules/01-architecture-invariants.md) and [05-testing-standards.md](../../rules/05-testing-standards.md).

---

## 1. Universal Personas & AiServices

Declare AiServices using Quarkus-LangChain4j annotations:
* **`FullStackPlannerAiService`:** Model `planner` (Gemini Pro / Claude). System prompt analyzes stories and outputs implementation DAGs (Cycle 5B).
* **`FullStackCodeSynthesizerAiService`:** Model `coder`. Executes Red-Green-Refactor inner TDD steps in isolated worktrees emitting typed UI events (`ADR-016`, Cycle 5B).
* **`UniversalArchitectGatekeeperAiService`:** Model `architect-gate` (`temperature = 0.0`). Returns JSON matching `GateVerdict` (`evaluateDiff`) and performs post-mortem rule distillation (`conductPostMortem`, `ADR-017`, Cycle 5B).
* **`SecurityEngineerAiService`:** Context-triggered pre-push security gate (`auditDiff`, 2-turn cap + HTTP 401/403/404 negative test enforcement, Cycle 9).
* **`RemoteRemediationAiService`:** Uses `RemediationChatModelSupplier` with `tools = { CodeWorkspaceTools.class, BackendBuildTool.class }` for CI, SonarCloud, and CodeRabbit review fixes.
* **`CodeRabbitTriageAiService`:** Uses `TriageChatModelSupplier` to classify bot review threads into `ReviewTriageDecision` (`ACCEPT_AND_FIX`, `REBUT_WITH_ADR`, `DISMISS`, `DEFER_TO_HUMAN`).
* *(Note: Offline Ollama `ModelRoutingService` fallback (`--offline`) is deferred to the Future Backlog.)*

---

## 2. Zero-Knowledge Dynamic Prompt Ingestion

* System prompts MUST contain zero hardcoded project names, framework keywords, build-tool names (`Maven`, `Gradle`, `pom.xml`), or fixed file paths (`ADR-001`, `ADR-002`).
* Ingest domain guidelines and architectural rules dynamically via template parameters (`{rulesContext}`, `{retrievedAdrs}`).

---

## 3. Pure-Java BM25 Retrieval & Deterministic Caching

* Local semantic search uses pure-Java inverted indexing (BM25) over rule summaries and ADRs. Zero C++ ONNX JNI libraries permitted.
* Gatekeeper audits at `temperature: 0.0` are cached using Caffeine:
  `@CacheResult(cacheName = "architect-verdicts")`
  Key: $\text{SHA-256}(\text{UnifiedDiff} + \text{RetrievedAdrsDigest})$.

---

## 4. 3-Tier Hierarchical Memory Invariants (ADR-011)

* **Tier 1 (Pinned System Invariants):** Immutable project guidelines and architecture rules (`SystemMessage`). Quarantined strictly to Tier 1; never placed in sliding scratchpad.
* **Tier 2 (Pinned Task Spec):** User story and approved implementation plan JSON (`UserMessage`).
* **Tier 3 (Sliding Scratchpad & Atomic Eviction):** Bounded by `MAX_SCRATCHPAD_TURNS`. Eviction MUST operate on complete atomic turns (purging the user prompt and all its answering assistant messages and tool execution results together) to prevent severed context and API 400 Bad Request errors.

---

## 5. Cognitive Test Engineering & Zero-Reflection Standards

* **Black-Box Turn Verification:** Memory tests (`HierarchicalMemoryStoreTest`) must strictly exercise public APIs (`add()`, `messages()`, `clear()`).
* **No Reflection:** Using `field.setAccessible(true)` to manipulate the internal `slidingScratchpad` is forbidden.
* **Atomic Eviction Assertions:** Verify that tool execution results are never orphaned when requests are trimmed, and verify that turn structure invariants hold without invasive state injection.
* **Real L2 AiService Proxy Verification:** Every `@RegisterAiService` interface MUST have at least one `@QuarkusTest` `*IT` injecting the real CDI proxy without `@InjectMock` (`aiServicesMustHaveRealQuarkusProxyIntegrationTest`), verifying template parameter binding, `@Tool` wiring, and structured output deserialization.
