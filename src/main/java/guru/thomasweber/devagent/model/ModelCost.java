package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.math.BigDecimal;

/**
 * Immutable value object grouping token consumption and USD cost for model invocations.
 */
@RegisterForReflection
public record ModelCost(long tokens, BigDecimal usd) {

    public static final ModelCost ZERO = new ModelCost(0L, BigDecimal.ZERO);

    public ModelCost {
        if (tokens < 0L) {
            throw new IllegalArgumentException("tokens must be non-negative");
        }
        if (usd.signum() < 0) {
            throw new IllegalArgumentException("usd must be non-negative");
        }
    }

    public static ModelCost of(long tokens, BigDecimal usd) {
        return new ModelCost(tokens, usd);
    }

    public ModelCost add(long deltaTokens, BigDecimal deltaUsd) {
        return new ModelCost(tokens + deltaTokens, usd.add(deltaUsd));
    }
}
