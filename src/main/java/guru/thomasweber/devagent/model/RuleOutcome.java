package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Lifecycle and distillation outcome of a retrospective learned rule (ADR-017).
 */
@RegisterForReflection
public enum RuleOutcome {
    NO_RULE,
    PROPOSED_NEW,
    AMENDED_EXISTING,
    ACTIVE,
    REJECTED
}
