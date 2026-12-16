package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelCostTest {

    @Test
    @DisplayName("Given zero constant - when accessed - then tokens are zero and usd is zero")
    void givenZeroConstant_whenAccessed_thenTokensAndUsdAreZero() {
        assertThat(ModelCost.ZERO.tokens()).isZero();
        assertThat(ModelCost.ZERO.usd()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("Given valid ModelCost - when adding delta tokens and usd - then returns accumulated ModelCost")
    void givenValidModelCost_whenAddingDelta_thenReturnsAccumulated() {
        ModelCost initial = new ModelCost(100L, new BigDecimal("0.0125"));

        ModelCost updated = initial.add(50L, new BigDecimal("0.0075"));

        assertThat(updated.tokens()).isEqualTo(150L);
        assertThat(updated.usd()).isEqualByComparingTo(new BigDecimal("0.0200"));
    }

    @Test
    @DisplayName("Given negative tokens or negative usd - when constructing ModelCost - then throws IllegalArgumentException")
    void givenNegativeValues_whenConstructing_thenThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> new ModelCost(-1L, BigDecimal.ZERO))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("tokens");

        BigDecimal negativeUsd = new BigDecimal("-0.01");
        assertThatThrownBy(() -> new ModelCost(10L, negativeUsd))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("usd");
    }
}
