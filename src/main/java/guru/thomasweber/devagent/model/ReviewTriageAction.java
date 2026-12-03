package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * CodeRabbit review thread triage action classification.
 */
@RegisterForReflection
public enum ReviewTriageAction {
    ACCEPT_AND_FIX,
    REBUT_WITH_ADR,
    DISMISS,
    DEFER_TO_HUMAN
}
