package guru.thomasweber.devagent.orchestration;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.BudgetExceededException;
import guru.thomasweber.devagent.model.BudgetSnapshot;
import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.CostUpdatedEvent;
import guru.thomasweber.devagent.model.ModelCost;
import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.model.UiEvent;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Task-scoped economic circuit breaker observing {@link CostUpdatedEvent} updates across
 * all cognitive phases and halting execution when USD or token hard ceilings are breached.
 */
@ApplicationScoped
@RegisterForReflection
public class TaskBudgetTracker {

    private static final ScopedValue<BudgetAccumulator> ACTIVE_BUDGET = ScopedValue.newInstance();

    private final Event<UiEvent> uiEvents;

    @Inject
    public TaskBudgetTracker(Event<UiEvent> uiEvents) {
        this.uiEvents = uiEvents;
    }

    public <T> T runWithinBudget(
        TaskId taskId,
        DevAgentConfig.BudgetConfig budgetConfig,
        Supplier<T> action
    ) {
        return runWithinBudget(taskId, budgetConfig, ModelCost.ZERO, action);
    }

    public <T> T runWithinBudget(
        TaskId taskId,
        DevAgentConfig.BudgetConfig budgetConfig,
        ModelCost initialConsumed,
        Supplier<T> action
    ) {
        BigDecimal maxUsd = BigDecimal.valueOf(budgetConfig.maxTaskCostUsd());
        long maxTokens = budgetConfig.maxTaskTokens();
        BudgetAccumulator accumulator = new BudgetAccumulator(taskId, maxUsd, maxTokens, initialConsumed);
        BudgetSnapshot initialSnapshot = accumulator.snapshot();
        if (initialSnapshot.exceeded()) {
            String message = "Budget ceiling exceeded for " + initialSnapshot.taskId() + ": " + initialSnapshot.breachReason();
            uiEvents.fire(UiEvent.error(initialSnapshot.taskId(), CognitivePhase.PLANNING.name(), message));
            throw new BudgetExceededException(initialSnapshot);
        }
        return ScopedValue.where(ACTIVE_BUDGET, accumulator).call(action::get);
    }

    public void onUiEvent(@Observes UiEvent event) {
        if (!ACTIVE_BUDGET.isBound() || !(event instanceof CostUpdatedEvent costEvent)) {
            return;
        }
        BudgetAccumulator accumulator = ACTIVE_BUDGET.get();
        if (!accumulator.taskId.equals(costEvent.taskId())) {
            return;
        }
        BudgetSnapshot snapshot = accumulator.accumulate(costEvent.modelCost());
        if (snapshot.exceeded()) {
            String message = "Budget ceiling exceeded for " + snapshot.taskId() + ": " + snapshot.breachReason();
            uiEvents.fire(UiEvent.error(snapshot.taskId(), costEvent.cognitivePhase().name(), message));
            throw new BudgetExceededException(snapshot);
        }
    }

    public Optional<BudgetSnapshot> currentSnapshot() {
        if (!ACTIVE_BUDGET.isBound()) {
            return Optional.empty();
        }
        return Optional.of(ACTIVE_BUDGET.get().snapshot());
    }

    private static final class BudgetAccumulator {

        private final TaskId taskId;
        private final BigDecimal maxUsd;
        private final long maxTokens;
        private final AtomicReference<ModelCost> consumed;

        private BudgetAccumulator(TaskId taskId, BigDecimal maxUsd, long maxTokens, ModelCost initialConsumed) {
            this.taskId = taskId;
            this.maxUsd = maxUsd;
            this.maxTokens = maxTokens;
            this.consumed = new AtomicReference<>(initialConsumed);
        }

        private BudgetSnapshot accumulate(ModelCost delta) {
            ModelCost updated = consumed.updateAndGet(current -> current.add(delta.tokens(), delta.usd()));
            return BudgetSnapshot.evaluate(taskId, updated, maxUsd, maxTokens);
        }

        private BudgetSnapshot snapshot() {
            return BudgetSnapshot.evaluate(taskId, consumed.get(), maxUsd, maxTokens);
        }
    }
}
