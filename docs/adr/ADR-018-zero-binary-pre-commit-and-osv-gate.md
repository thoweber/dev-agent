# ADR-018: Zero-Binary Pre-Commit Secret and OSV.dev Vulnerability Gate

* **Status:** Accepted
* **Date:** 2026-12-04

## Context
Waiting for remote CI to catch leaked credentials or vulnerable Maven dependencies wastes push/poll cycles and risks committing sensitive material or known CVEs to remote branches. At the same time, shelling out to external CLI scanners (`gitleaks`, `trivy`, Python/Go binaries) violates cross-platform portability and GraalVM Mandrel self-containment ([ADR-001](ADR-001-quarkus-picocli-native-cli.md), [ADR-005](ADR-005-pure-java-bm25-retrieval.md)).

## Decision
Implement an in-process, zero-binary pre-commit gate executed deterministically inside the worktree verification pipeline prior to internal AI gatekeeper review and `git commit`:
1. **In-Process Secret & Entropy Scan:** Scan staged/modified worktree diffs in pure Java combining curated credential regex signatures (`SecretRedactionFilter` patterns) and Shannon entropy checks, failing closed before any commit or remote push.
2. **In-Process OSV.dev Dependency Audit:** Whenever `pom.xml` changes inside the worktree diff, parse added/updated Maven coordinates (`groupId:artifactId`, version) and query `https://api.osv.dev/v1/querybatch` using the Quarkus REST client transport boundary (`ADR-014` + `RemoteEndpointValidator`) to block known vulnerable dependencies before PR submission (skipped gracefully in `--offline` mode).

## Consequences

### Positive
* Eliminates external binary dependencies and JNI bindings, maintaining full Mandrel native portability on Linux, macOS, and WSL2.
* Catches secrets and CVE regressions locally before Git history or remote APIs are touched.
* Establishes clean `first_candidate_sha` checkpoints after deterministic security checks succeed ([ADR-017](ADR-017-unified-retrospective-learning-loop.md)).

### Negative
* Live dependency vulnerability queries require outbound HTTPS connectivity to `api.osv.dev` unless running with `--offline`.

## Non-Negotiable Invariants
* Pre-commit scanning MUST execute strictly in-process in pure Java with zero external OS scanner subprocesses or JNI libraries.
* Outbound `OSV.dev` HTTP calls MUST stay quarantined inside approved boundary adapters validated by `RemoteEndpointValidator` ([ADR-014](ADR-014-boundary-transfer-vs-domain-models.md)).
* Detected secrets MUST halt the commit/push pipeline immediately without printing raw matched credential values to logs or terminal output ([ADR-008](ADR-008-context-aware-secret-redaction.md)).
