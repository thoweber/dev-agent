# ADR-015: Separation of Concerns as Primary Design Priority (Pragmatic SOLID & CUPID)

* **Status:** Accepted
* **Date:** 2026-12-03

## Context
During rapid feature delivery across CLI, workspace isolation, cognitive retrieval, and remote CI/PR orchestration, helper and infrastructure classes tend to accumulate unrelated responsibilities (e.g., combining ADR BM25 retrieval, project rules scanning, local build execution, and gatekeeper checks inside one `*Helper`, mixing REST proxy instantiation with signed HTTP redirect log streaming inside a `*Factory`, or combining Git remote parsing with multi-vendor credential environment lookups inside one `*Resolver`).

When a class serves multiple unrelated reasons to change:
1. Services are forced to depend on bloated collaborators only to use a fraction of their surface area.
2. Layer boundaries blur across `cognitive/`, `workspace/`, and `remote/`.
3. Constructor fan-in grows, obscuring orchestration flow and complicating isolated unit testing.

At the same time, over-indexing on speculative interfaces or rigid ceremony for every helper creates unnecessary indirection that slows comprehension and AOT native maintenance. A clear priority ordering is needed.

## Decision
1. **Separation of Concerns (SoC) & Hexagonal Layer Alignment Are Top Priority:**
   - Every production class MUST have a single, clearly articulated responsibility aligned with its role in `dev-agent`'s **Hexagonal Architecture**:
     - **Domain Core (`model/`):** Pure immutable domain models, value objects, and verdicts with zero adapter or transport dependencies (`ADR-014`).
     - **Application & Cognitive Core (`cognitive/`):** Planning, BM25 ADR discovery/retrieval (`AdrContextRetriever`), gatekeeping, and circuit breaking—never owning remote HTTP transport, database entities, or CLI formatting.
     - **Driving / Inbound Adapters (`cli/`, `gui/`, `tool/`):** Translate CLI commands, UI actions, and sandboxed `@Tool` invocations into application operations.
     - **Driven / Outbound Ports & Adapters (`spi/`, `workspace/`, `entity/`, `remote/`):** Isolate build/framework SPIs (`spi/`), filesystem/rules/worktree/subprocess mechanics (`workspace/`, including `WorkspaceRulesLoader`), relational persistence (`entity/`), and remote API gateways/clients/credentials (`remote/`).
   - **Prohibition of Catch-All Helpers:** Generic `*Helper`, `*Support`, `*Manager`, or overloaded `*Factory`/`*Resolver` classes that mix orthogonal concerns MUST be decomposed into cohesive, domain-named beans (e.g., `AdrContextRetriever` in `cognitive/`, `WorkspaceRulesLoader` in `workspace/`, `PrePushChangeVerifier`, `VerifiedBranchPublisher`, `PollingBackoff`, `GitHubJobLogDownloader`, `RemoteAuthHeaders`, `GraphQlErrorValidator`, `RemoteCredentialsResolver`, and `RemotePhaseTracker` in `remote/`).
   - **Hexagonal Dependency Direction:** Domain (`model/`) and Cognitive Core (`cognitive/`) MUST remain independent of inbound (`cli/`, `gui/`) and outbound (`remote/`, `entity/`) adapters; outbound remote adapters (`remote/`) MUST NOT absorb cognitive retrieval or workspace configuration loading logic.
   - **Lean Collaborator Surface:** Orchestrators coordinate cohesive collaborators cleanly rather than inline mixing telemetry emission, persistence fallbacks, HTTP transport details, and domain decisions.
2. **Pragmatic Application of Other SOLID & CUPID Principles:**
   - Remaining SOLID principles (Open-Closed SPI extensibility per `ADR-002`, Liskov Substitution, Interface Segregation, Dependency Inversion via constructor injection) and CUPID properties (Composable, Unix-like single purpose, Predictable, Idiomatic Java 25, Domain-based naming) apply as strong engineering guidelines.
   - However, they are applied with engineering judgment rather than dogma: do NOT introduce speculative interfaces for single-implementation internal services or fragment trivial cohesive logic into excessive indirection unless a genuine variation axis, boundary (`ADR-014`), or testability seam exists.
3. **Rule Integration:**
   - Amend `.agents/rules/02-coding-standards.md` and `AGENTS.md` to enforce Separation of Concerns as a non-negotiable review and implementation gate while preserving pragmatic balance for remaining SOLID/CUPID guidelines.

## Consequences
### Positive
* Eliminates multi-purpose "hodgepodge" classes (`*Helper`, `*Support`) and aligns every component's package, name, and dependencies with its true responsibility.
* Reduces constructor bloat and keeps unit tests focused on small, predictable contracts.
* Prevents over-engineering from speculative interfaces where concrete CDI beans suffice.

### Negative
* Requires deliberate naming and decomposition discipline when adding shared cross-cutting behavior instead of appending methods to an existing utility class.

## Non-Negotiable Invariants
* No class may bundle unrelated cross-layer concerns (cognitive retrieval, workspace file loading, build execution, Git publishing, HTTP client instantiation, credential resolution, and telemetry) behind a catch-all helper or overloaded factory/resolver.
* When a class accumulates distinct responsibilities serving different callers, split them into focused, domain-named components in their proper architectural packages.
