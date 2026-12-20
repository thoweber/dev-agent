package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.BudgetExceededException;
import guru.thomasweber.devagent.model.BudgetSnapshot;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiagnosticLevel;
import guru.thomasweber.devagent.model.ModelCost;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import guru.thomasweber.devagent.testutil.RecordingCdiEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TaskBudgetTrackerTest {

    private static final TaskId TASK_ID = TaskId.of("TASK-015");

    private static DevAgentConfig.BudgetConfig budgetConfig(double maxUsd, long maxTokens, String onExceeded) {
        DevAgentConfig.BudgetConfig config = mock(DevAgentConfig.BudgetConfig.class);
        when(config.maxTaskCostUsd()).thenReturn(maxUsd);
        when(config.maxTaskTokens()).thenReturn(maxTokens);
        when(config.onLimitExceeded()).thenReturn(onExceeded);
        return config;
    }

    @Test
    @DisplayName("Given no active budget scope - when CostUpdatedEvent is observed - then ignores cleanly")
    void testInactiveScopeIsNoOp() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskBudgetTracker tracker = new TaskBudgetTracker(events);

        tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.CODER, "model", 500_000, 0, new BigDecimal("5.00"), false));

        assertThat(tracker.currentSnapshot()).isEmpty();
        assertThat(events.events()).isEmpty();
    }

    @Test
    @DisplayName("Given active budget scope - when cost events accumulate across phases within limits - then tracks totals")
    void testAccumulatesAcrossPhasesWithinBudget() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskBudgetTracker tracker = new TaskBudgetTracker(events);

        BudgetSnapshot result = tracker.runWithinBudget(TASK_ID, budgetConfig(2.00, 250_000L, "rollback"), () -> {
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.PLANNING, "planner", 10_000, 5_000, new BigDecimal("0.25"), false));
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.GATEKEEPER, "gate", 8_000, 2_000, new BigDecimal("0.10"), false));
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.CODER, "coder", 50_000, 15_000, new BigDecimal("0.80"), false));
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.REMEDIATION, "rem", 10_000, 5_000, new BigDecimal("0.20"), false));
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.RETROSPECTIVE, "retro", 5_000, 2_000, new BigDecimal("0.05"), false));
            // Unrelated task event must not pollute current scope
            tracker.onUiEvent(UiEvent.cost(TaskId.of("TASK-999"), CognitivePhase.CODER, "other", 999_999, 0, new BigDecimal("99.00"), false));
            // Non-cost event must be ignored
            tracker.onUiEvent(UiEvent.info(TASK_ID, "CODER", "progress"));
            return tracker.currentSnapshot().orElseThrow();
        });

        assertThat(result.exceeded()).isFalse();
        assertThat(result.consumed().tokens()).isEqualTo(112_000L);
        assertThat(result.consumed().usd()).isEqualByComparingTo(new BigDecimal("1.40"));
        assertThat(events.events()).isEmpty();
    }

    @Test
    @DisplayName("Given active budget scope - when cumulative USD exceeds ceiling - then emits ERROR DiagnosticEvent and throws BudgetExceededException")
    void testUsdBreachEmitsDiagnosticAndThrows() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskBudgetTracker tracker = new TaskBudgetTracker(events);

        DevAgentConfig.BudgetConfig cfg = budgetConfig(2.00, 250_000L, "rollback");

        assertThatThrownBy(() -> tracker.runWithinBudget(TASK_ID, cfg, () -> {
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.PLANNING, "planner", 1_000, 500, new BigDecimal("1.25"), false));
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.CODER, "coder", 2_000, 1_000, new BigDecimal("0.90"), false));
            return "unreachable";
        }))
            .isInstanceOf(BudgetExceededException.class)
            .satisfies(ex -> {
                BudgetSnapshot snap = ((BudgetExceededException) ex).snapshot();
                assertThat(snap.exceeded()).isTrue();
                assertThat(snap.consumed().usd()).isEqualByComparingTo(new BigDecimal("2.15"));
                assertThat(snap.consumed().tokens()).isEqualTo(4_500L);
            });

        assertThat(events.events())
            .hasSize(1)
            .first()
            .isInstanceOfSatisfying(DiagnosticEvent.class, diag -> {
                assertThat(diag.level()).isEqualTo(DiagnosticLevel.ERROR);
                assertThat(diag.taskId()).isEqualTo(TASK_ID);
                assertThat(diag.message()).contains("Budget ceiling exceeded");
            });
    }

    @Test
    @DisplayName("Given concurrent scopes on different threads - when accumulating usage - then budgets remain strictly isolated")
    void testConcurrentScopesIsolated() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskBudgetTracker tracker = new TaskBudgetTracker(events);
        DevAgentConfig.BudgetConfig cfgA = budgetConfig(5.00, 100_000L, "rollback");
        DevAgentConfig.BudgetConfig cfgB = budgetConfig(5.00, 100_000L, "rollback");
        AtomicReference<Long> tokensA = new AtomicReference<>();
        AtomicReference<Long> tokensB = new AtomicReference<>();

        CompletableFuture<Void> f1 = CompletableFuture.runAsync(() ->
            tracker.runWithinBudget(TaskId.of("TASK-A"), cfgA, () -> {
                tracker.onUiEvent(UiEvent.cost(TaskId.of("TASK-A"), CognitivePhase.CODER, "m", 10_000, 0, new BigDecimal("0.10"), false));
                tokensA.set(tracker.currentSnapshot().orElseThrow().consumed().tokens());
                return null;
            })
        );
        CompletableFuture<Void> f2 = CompletableFuture.runAsync(() ->
            tracker.runWithinBudget(TaskId.of("TASK-B"), cfgB, () -> {
                tracker.onUiEvent(UiEvent.cost(TaskId.of("TASK-B"), CognitivePhase.CODER, "m", 42_000, 0, new BigDecimal("0.40"), false));
                tokensB.set(tracker.currentSnapshot().orElseThrow().consumed().tokens());
                return null;
            })
        );

        CompletableFuture.allOf(f1, f2).join();
        assertThat(tokensA.get()).isEqualTo(10_000L);
        assertThat(tokensB.get()).isEqualTo(42_000L);
        assertThat(tracker.currentSnapshot()).isEmpty();
    }

    @Test
    @DisplayName("Given active budget scope - when token ceiling breached below USD limit - then emits ERROR diagnostic, throws, and unbinds scope")
    void testTokenOnlyBreachAndScopeCleanup() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskBudgetTracker tracker = new TaskBudgetTracker(events);
        DevAgentConfig.BudgetConfig cfg = budgetConfig(5.00, 10_000L, "rollback");

        assertThatThrownBy(() -> tracker.runWithinBudget(TASK_ID, cfg, () -> {
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.CODER, "coder", 12_000, 500, new BigDecimal("0.05"), false));
            return "unreachable";
        }))
            .isInstanceOf(BudgetExceededException.class)
            .satisfies(ex -> assertThat(((BudgetExceededException) ex).snapshot().breachReason()).contains("tokens"));

        assertThat(tracker.currentSnapshot()).isEmpty();
        assertThat(events.events())
            .singleElement()
            .isInstanceOfSatisfying(DiagnosticEvent.class, diag -> {
                assertThat(diag.level()).isEqualTo(DiagnosticLevel.ERROR);
                assertThat(diag.message()).contains("tokens");
            });
    }

    @Test
    @DisplayName("Given pre-existing task spend - when seeded scope receives delta crossing ceiling - then enforces cumulative budget")
    void testSeededInitialSpendEnforced() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskBudgetTracker tracker = new TaskBudgetTracker(events);
        DevAgentConfig.BudgetConfig cfg = budgetConfig(2.00, 100_000L, "rollback");
        ModelCost priorSpend = ModelCost.of(60_000L, new BigDecimal("1.50"));

        assertThatThrownBy(() -> tracker.runWithinBudget(TASK_ID, cfg, priorSpend, () -> {
            tracker.onUiEvent(UiEvent.cost(TASK_ID, CognitivePhase.CODER, "coder", 5_000, 1_000, new BigDecimal("0.60"), false));
            return "unreachable";
        }))
            .isInstanceOf(BudgetExceededException.class)
            .satisfies(ex -> {
                BudgetSnapshot snap = ((BudgetExceededException) ex).snapshot();
                assertThat(snap.consumed().usd()).isEqualByComparingTo(new BigDecimal("2.10"));
                assertThat(snap.consumed().tokens()).isEqualTo(66_000L);
            });
    }

    @Test
    @DisplayName("Given seeded spend already above ceiling - when runWithinBudget starts - then throws before executing action")
    void testAlreadyExceededSeededSpendStopsImmediately() {
        RecordingCdiEvent<UiEvent> events = new RecordingCdiEvent<>();
        TaskBudgetTracker tracker = new TaskBudgetTracker(events);
        DevAgentConfig.BudgetConfig cfg = budgetConfig(2.00, 100_000L, "rollback");
        ModelCost overBudget = ModelCost.of(10_000L, new BigDecimal("2.50"));

        assertThatThrownBy(() -> tracker.runWithinBudget(TASK_ID, cfg, overBudget, () -> {
            throw new AssertionError("action must not execute when already over budget");
        }))
            .isInstanceOf(BudgetExceededException.class)
            .satisfies(ex -> assertThat(((BudgetExceededException) ex).snapshot().exceeded()).isTrue());
        assertThat(events.events()).hasSize(1);
    }
}
