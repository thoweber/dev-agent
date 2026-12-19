package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BudgetSnapshotTest {

    private static final TaskId TASK_ID = TaskId.of("TASK-015");

    @Test
    @DisplayName("Given usage strictly equal to ceilings - when evaluating budget snapshot - then not exceeded with zero remaining")
    void testExactCeilingNotExceeded() {
        ModelCost consumed = ModelCost.of(250_000L, new BigDecimal("2.00"));

        BudgetSnapshot snapshot = BudgetSnapshot.evaluate(TASK_ID, consumed, new BigDecimal("2.00"), 250_000L);

        assertThat(snapshot.exceeded()).isFalse();
        assertThat(snapshot.breachReason()).isEmpty();
        assertThat(snapshot.remainingUsd()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(snapshot.remainingTokens()).isZero();
        assertThat(snapshot.toBuilder().build()).isEqualTo(snapshot);
    }

    @Test
    @DisplayName("Given USD spend exceeds ceiling by fraction of a cent - when evaluating budget snapshot - then marks exceeded")
    void testUsdCeilingExceeded() {
        ModelCost consumed = ModelCost.of(1_000L, new BigDecimal("2.000001"));

        BudgetSnapshot snapshot = BudgetSnapshot.evaluate(TASK_ID, consumed, new BigDecimal("2.00"), 250_000L);

        assertThat(snapshot.exceeded()).isTrue();
        assertThat(snapshot.breachReason()).contains("USD", "2.000001", "2.00");
        assertThat(snapshot.remainingUsd()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(snapshot.remainingTokens()).isEqualTo(249_000L);
    }

    @Test
    @DisplayName("Given token consumption exceeds ceiling - when evaluating budget snapshot - then marks exceeded")
    void testTokenCeilingExceeded() {
        ModelCost consumed = ModelCost.of(250_001L, new BigDecimal("0.50"));

        BudgetSnapshot snapshot = BudgetSnapshot.evaluate(TASK_ID, consumed, new BigDecimal("2.00"), 250_000L);

        assertThat(snapshot.exceeded()).isTrue();
        assertThat(snapshot.breachReason()).contains("tokens", "250001", "250000");
        assertThat(snapshot.remainingTokens()).isZero();
        assertThat(snapshot.remainingUsd()).isEqualByComparingTo(new BigDecimal("1.50"));
    }

    @Test
    @DisplayName("Given both USD and token ceilings exceeded - when evaluating budget snapshot - then reports both reasons")
    void testBothCeilingsExceeded() {
        ModelCost consumed = ModelCost.of(300_000L, new BigDecimal("3.50"));

        BudgetSnapshot snapshot = BudgetSnapshot.evaluate(TASK_ID, consumed, new BigDecimal("2.00"), 250_000L);

        assertThat(snapshot.exceeded()).isTrue();
        assertThat(snapshot.breachReason()).contains("USD", "tokens");
    }

    @Test
    @DisplayName("Given zero cost and token limits - when any positive usage recorded - then immediately marks exceeded")
    void testZeroLimitsExceededOnAnyUsage() {
        ModelCost consumed = ModelCost.of(1L, BigDecimal.ZERO);

        BudgetSnapshot snapshot = BudgetSnapshot.evaluate(TASK_ID, consumed, BigDecimal.ZERO, 0L);

        assertThat(snapshot.exceeded()).isTrue();
        assertThat(new BudgetExceededException(snapshot).snapshot()).isEqualTo(snapshot);
    }

    @Test
    @DisplayName("Given negative ceiling values - when evaluating budget snapshot - then rejects invalid limits")
    void testRejectsNegativeLimits() {
        BigDecimal negativeUsd = new BigDecimal("-0.01");
        assertThatThrownBy(() -> BudgetSnapshot.evaluate(TASK_ID, ModelCost.ZERO, negativeUsd, 100L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BudgetSnapshot.evaluate(TASK_ID, ModelCost.ZERO, BigDecimal.ONE, -1L))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
