package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Thrown when cumulative task consumption exceeds configured USD or token hard ceilings.
 */
@RegisterForReflection
public class BudgetExceededException extends RuntimeException {

    private final transient BudgetSnapshot snapshot;

    public BudgetExceededException(BudgetSnapshot snapshot) {
        super("Budget ceiling exceeded for " + snapshot.taskId() + ": " + snapshot.breachReason());
        this.snapshot = snapshot;
    }

    public BudgetSnapshot snapshot() {
        return snapshot;
    }
}
