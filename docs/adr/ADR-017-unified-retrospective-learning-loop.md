# ADR-017: Unified Pre-Push and Post-Push Retrospective Learning Loop

* **Status:** Accepted
* **Date:** 2026-12-04

## Context
Autonomous engineering agents lose high-signal feedback if architectural gate rejections (`UniversalArchitectGatekeeperAiService`, and later `SecurityEngineerAiService`) and remote PR remediation turns (CI failures, SonarCloud issues, CodeRabbit findings, and human review overrides) disappear when a branch completes. Conversely, auto-promoting unvetted LLM reflections straight into active project rules risks polluting `Bm25Retriever` indexing ([ADR-005](ADR-005-pure-java-bm25-retrieval.md)) and triggering self-reinforcing regressions.

## Decision
Implement a unified pre-push + post-push post-mortem learning pipeline (`conductPostMortem`) with strict anti-poisoning and zero-waste guards:
1. **Baseline Candidate Snapshot (`first_candidate_sha`):** Capture `first_candidate_sha` via `git stash create` immediately after local TDD verification and deterministic pre-commit gates pass, before internal AI review gates run.
2. **Structured Turn Attribution:** Record internal AI gate rejections (`ARCHITECT_GATE`, `SECURITY_GATE:<CWE-ID>`) in `internal_review_turns` and remote PR gate fixes (`REMOTE_CI`, `SONAR:<ruleKey>`, `CODERABBIT`, `HUMAN_OVERRIDE`) in `remote_remediation_turns`.
3. **Clean-Run Fast Skip:** Whenever `internal_review_turns == 0 && remote_remediation_turns == 0` (`first_candidate_sha.equals(final_commit_sha)`), skip `conductPostMortem(...)` at $\$0.00$ spend.
4. **Two-Tier Markdown Output & Anti-Poisoning Gate:** Feed `git diff <first_candidate_sha>..<final_commit_sha>` and the remediation dossier into `UniversalArchitectGatekeeperAiService.conductPostMortem(...)` (`temperature: 0.0`). Write raw post-mortems to `.agents/lessons/<task-id>.md` and deduplicated candidate rules to `.agents/rules/learned/<topic-slug>.md` with `status: proposed` frontmatter (or `AMENDED_EXISTING` / `NO_RULE`), requiring human review before promotion to `ACTIVE`.
5. **Relational Audit (`lesson_retrospectives`):** Persist execution outcomes in a centralized H2 table (`lesson_retrospectives` via an encapsulated `@Entity` inside `guru.thomasweber.devagent.entity`, per [ADR-012](ADR-012-entity-encapsulation-and-domain-mapping.md)) and tag retrospective LLM calls in `MetricLogEntity` with `cognitive_phase = 'RETROSPECTIVE'`.

## Consequences

### Positive
* Eliminates wasted retrospective LLM calls on clean first-pass runs.
* Creates cross-tool portable Markdown lessons (`.agents/lessons/`) alongside structured telemetry for `metrics --learning` and `dev-agent eval`.
* Protects BM25 rule quality against hallucinated or redundant rule proliferation via deduplication (`AMENDED_EXISTING`, `NO_RULE`) and human approval (`status: proposed` -> `ACTIVE`).

### Negative
* Adds a new H2 entity/table (`lesson_retrospectives`) and human triage workflow for proposed learned rules.

## Non-Negotiable Invariants
* Learned rule files under `.agents/rules/learned/` MUST default to `status: proposed`; unapproved `proposed` or `rejected` rules MUST NOT silently override core project ADRs during BM25 retrieval.
* All `LessonRetrospectiveEntity` persistence stays quarantined inside `guru.thomasweber.devagent.entity` ([ADR-012](ADR-012-entity-encapsulation-and-domain-mapping.md)).
* All diff/dossier inputs passed to `conductPostMortem` must respect `SecretRedactionFilter` boundaries for remote logs while keeping audit entities safe ([ADR-008](ADR-008-context-aware-secret-redaction.md)).
