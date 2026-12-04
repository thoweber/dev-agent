# ADR-016: Typed UI Events and Lazy Terminal Shell Decoupling

* **Status:** Accepted
* **Date:** 2026-12-04

## Context
Cognitive loops, tool calls, build verification, and remote delivery stages need to stream real-time progress without coupling the core orchestration engine to raw `System.out` writes or forcing heavy terminal library initialization (`JLine 3`) on one-shot CLI invocations (`status`, `logs`, `metrics`, `doctor`), which must sustain a $<50\text{ ms}$ native cold-boot SLA ([ADR-001](ADR-001-quarkus-picocli-native-cli.md)).

## Decision
Decouple cognitive execution from presentation through an immutable, typed UI event contract and lazy terminal initialization:
1. **Typed UI Events (Cycle 5B):** Cognitive orchestration and tool execution adapters emit strongly-typed, `@RegisterForReflection` immutable records (`TokenDeltaEvent`, `ToolStartedEvent`, `DiffApprovalEvent`, `DiagnosticEvent`, `CostUpdatedEvent`) through a Quarkus event / sink abstraction rather than raw `System.out` calls.
2. **Headless & Non-Interactive Consumers:** Foreground one-shot and detached background commands (`feature`, `worker`, `status`, `logs`) write secret-scrubbed logs or JSON/Markdown outputs with zero terminal raw-mode overhead.
3. **Lazy Interactive Shell (Cycle 7):** The interactive `JLine 3` TUI (`dev-agent` / `dev-agent chat`) subscribes to these same typed UI events and initializes raw terminal mode strictly when an interactive session is launched.

## Consequences

### Positive
* Preserves $<50\text{ ms}$ native cold-start latency for all non-interactive CLI subcommands.
* Enables clean attachment of `JLine 3` diffs (`[y/a/n/e]`), `Shift+Tab` mode cycling, and telemetry footers without refactoring cognitive services.
* Simplifies unit testing of UI output sequencing by asserting on typed event streams.

### Negative
* Requires defining explicit `@RegisterForReflection` event records and dispatching through an event publisher boundary.

## Non-Negotiable Invariants
* Cognitive services (`cognitive/`) must never assume an active interactive TTY or invoke raw `System.out.print*` directly for streaming progress.
* One-shot CLI subcommands must never eagerly initialize `JLine 3` terminal raw mode at Quarkus startup.
* All UI event records carrying tool output or diagnostics must apply context-aware secret scrubbing (`SecretRedactionFilter`) before display or persistence ([ADR-008](ADR-008-context-aware-secret-redaction.md)).
