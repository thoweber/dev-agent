# ADR-014: Strict Separation of Boundary/Transfer Objects from Domain Models

* **Status:** Accepted
* **Date:** 2026-12-03

## Context
As `dev-agent` integrates with external systems across persistence, local filesystem sockets, subprocess tooling, CLI/web UI, and remote REST/GraphQL APIs (GitHub Actions, GitHub GraphQL, SonarCloud), allowing external transport or infrastructure representations to leak across package boundaries creates tight coupling and architectural fragility:
1. **Remote API Serialization Coupling:** Passing wire DTOs (`GitHubDtos`, `SonarCloudDtos`, Jackson `JsonNode`, JAX-RS `Response`) directly through orchestration or remediation logic couples business workflows to vendor JSON schemas and pagination envelopes.
2. **Persistence & ORM Leakage (`ADR-012`):** Exposing JPA/Panache `@Entity` objects beyond `entity/` risks `LazyInitializationException` and couples domain orchestration to relational schemas.
3. **Filesystem, Socket & Subprocess Coupling:** Allowing callers outside `workspace/` to consume raw `ProcessBuilder`/`ProcessResult` streams, raw filesystem paths, `.git` internals, or raw `state.json` payloads bypasses canonical path jails (`ADR-003`), secret redaction (`ADR-008`), and SPI abstractions (`ADR-002`).
4. **Domain Model Contamination:** Importing JAX-RS, REST client, JPA, Picocli, Jackson `ObjectMapper`/`JsonNode`, or UI transport classes inside `guru.thomasweber.devagent.model` pollutes core immutable domain models and breaks AOT/boundary portability.

## Decision
Enforce strict separation between **boundary/transfer representations** and **immutable domain models** (`guru.thomasweber.devagent.model`) across every external boundary:
1. **Remote API Boundaries (`guru.thomasweber.devagent.remote`):**
   - Declarative REST/GraphQL clients (`@RegisterRestClient`), HTTP `Response`s, raw `JsonNode` trees, and transport DTOs (`GitHubDtos`, `SonarCloudDtos`) remain quarantined inside `remote/` and must never be exposed outside `remote/`.
   - Explicit boundary gateways (`GitHubCiGateway`, `SonarCloudGateway`, `CodeRabbitGraphQlGateway`, `DraftPullRequestService`) translate external payloads into immutable domain records (`CiCheckRun`, `SonarIssue`, `SonarQualityGateResult`, `PullRequestRef`, `ReviewThread`, `ReviewComment`) immediately at the boundary.
2. **Persistence Boundaries (`guru.thomasweber.devagent.entity`, extending `ADR-012`):**
   - `@Entity` classes remain strictly confined to `entity/` and map at `TaskPersistenceService` into `TaskRun` and `StepAudit`.
3. **Filesystem, State Socket & Subprocess Boundaries (`guru.thomasweber.devagent.workspace`, `ADR-003`/`004`/`006`):**
   - Raw filesystem descriptors, `.git` internals, `state.json` serialization, and raw OS subprocess IO remain encapsulated inside `workspace/` boundary services (`StateSocketService`, `GitWorktreeService`, `SubprocessExecutor`, `BackendBuildService`, `WorkspaceJailValidator`), crossing into domain workflows via typed models (`RepoPath`, `SanitizedOutput`, `SanitizedLog`, `WorktreeState`, `WorktreeAllocation`, `TaskId`, `BranchName`).
4. **CLI & Presentation Boundaries (`cli/`, `gui/`):**
   - Picocli option/command types and HTTP/Vert.x UI DTOs map at presentation edges into domain commands/models (`ExecutionRequest`, `WorktreeState`) and never enter `model/`, `cognitive/`, or `remote/`.
5. **Domain Model Purity & ArchUnit Enforcement:**
   - Classes in `guru.thomasweber.devagent.model` must have zero dependencies on `..entity..`, `..remote..`, `..cli..`, `..gui..`, `jakarta.persistence..`, `jakarta.ws.rs..`, `org.eclipse.microprofile.rest.client..`, `picocli..`, or `com.fasterxml.jackson.databind..`.
   - Enforced continuously via `AgentArchitectureTest`.

## Consequences
### Positive
* Vendor API changes (GitHub REST/GraphQL, SonarCloud), database migrations, or CLI/UI schema updates are localized strictly to their boundary gateways/adapters.
* Business orchestration, prompt formatting, commit synthesis, and unit tests operate cleanly on immutable, reflection-registered domain records.
* Boundary isolation across remote, database, process, and CLI layers is mechanically verified by ArchUnit on every build.

### Negative
* Requires explicit gateway mappers at external boundaries rather than passing raw DTOs or entities directly into service methods.

## Non-Negotiable Invariants
* `guru.thomasweber.devagent.model..` must never depend on adapter packages (`..entity..`, `..remote..`, `..cli..`, `..gui..`) or transport/persistence frameworks.
* Wire DTOs (`*Dtos`), REST/GraphQL clients (`@RegisterRestClient`), and JPA `@Entity` classes must never be accessed outside their owning adapter packages.
