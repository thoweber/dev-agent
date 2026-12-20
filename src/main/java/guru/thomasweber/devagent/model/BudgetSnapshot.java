package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Immutable snapshot comparing cumulative task usage against configured budget ceilings.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record BudgetSnapshot(
    TaskId taskId,
    ModelCost consumed,
    ModelCost maxCost,
    boolean exceeded,
    String breachReason
) {

    public static BudgetSnapshot evaluate(
        TaskId taskId,
        ModelCost consumed,
        BigDecimal maxCostUsd,
        long maxTokens
    ) {
        if (maxCostUsd.signum() < 0) {
            throw new IllegalArgumentException("maxCostUsd must be non-negative");
        }
        if (maxTokens < 0L) {
            throw new IllegalArgumentException("maxTokens must be non-negative");
        }
        List<String> reasons = new ArrayList<>();
        if (consumed.usd().compareTo(maxCostUsd) > 0) {
            reasons.add("USD spend " + consumed.usd().toPlainString() + " exceeded limit " + maxCostUsd.toPlainString());
        }
        if (consumed.tokens() > maxTokens) {
            reasons.add("tokens " + consumed.tokens() + " exceeded limit " + maxTokens);
        }
        boolean isExceeded = !reasons.isEmpty();
        String reason = isExceeded ? String.join("; ", reasons) : "";
        return BudgetSnapshot.builder()
            .taskId(taskId)
            .consumed(consumed)
            .maxCost(ModelCost.of(maxTokens, maxCostUsd))
            .exceeded(isExceeded)
            .breachReason(reason)
            .build();
    }

    public long maxTokens() {
        return maxCost.tokens();
    }

    public BigDecimal remainingUsd() {
        BigDecimal diff = maxCost.usd().subtract(consumed.usd());
        return diff.signum() < 0 ? BigDecimal.ZERO : diff;
    }

    public long remainingTokens() {
        long diff = maxCost.tokens() - consumed.tokens();
        return Math.max(0L, diff);
    }
}
