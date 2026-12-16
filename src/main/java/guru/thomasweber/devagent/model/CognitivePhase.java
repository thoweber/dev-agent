package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Cognitive execution phases for cost and latency telemetry isolation (ADR-017).
 */
@RegisterForReflection
public enum CognitivePhase {
    PLANNING,
    GATEKEEPER,
    CODER,
    REMEDIATION,
    RETROSPECTIVE,
    SECURITY
}
