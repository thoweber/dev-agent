package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class ModelCostEstimatorTest {

    @Test
    @DisplayName("Given zero prompt and completion tokens - when estimating USD cost - then returns ZERO")
    void testZeroTokensZeroCost() {
        assertThat(ModelCostEstimator.estimateUsd("gemini-2.5-flash", 0, 0)).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(ModelCostEstimator.estimateUsd("unknown", -5, -1)).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("Given known model families - when estimating USD cost - then applies family pricing tiers")
    void testModelFamilyPricing() {
        BigDecimal flash = ModelCostEstimator.estimateUsd("gemini-2.5-flash", 100_000, 10_000);
        BigDecimal pro = ModelCostEstimator.estimateUsd("gemini-2.5-pro", 100_000, 10_000);
        BigDecimal sonnet = ModelCostEstimator.estimateUsd("claude-3-5-sonnet", 100_000, 10_000);
        BigDecimal fallback = ModelCostEstimator.estimateUsd("custom-model", 100_000, 10_000);

        assertThat(flash).isEqualByComparingTo(new BigDecimal("0.055000"));
        assertThat(pro).isEqualByComparingTo(new BigDecimal("0.225000"));
        assertThat(sonnet).isEqualByComparingTo(new BigDecimal("0.450000"));
        assertThat(fallback).isEqualByComparingTo(new BigDecimal("0.140000"));
        assertThat(ModelCostEstimator.estimateUsd("gemini-2.5-flash", 0, 1_000)).isPositive();
        assertThat(ModelCostEstimator.estimateUsd("gemini-2.5-flash", 1_000, 0)).isPositive();
        assertThat(ModelCostEstimator.estimateUsd("claude-opus-4", 10_000, 1_000))
            .isEqualByComparingTo(new BigDecimal("0.225000"));
        assertThat(ModelCostEstimator.estimateUsd("my-proxy-model", 100_000, 10_000))
            .isEqualByComparingTo(new BigDecimal("0.140000"));
        assertThat(ModelCostEstimator.estimateUsd("prototype-llm", 100_000, 10_000))
            .isEqualByComparingTo(new BigDecimal("0.140000"));
    }
}
