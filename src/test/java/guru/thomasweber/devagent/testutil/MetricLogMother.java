package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.CognitivePhase;
import guru.thomasweber.devagent.model.MetricLog;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Canonical test data mother for {@link MetricLog} records.
 */
public final class MetricLogMother {

    private MetricLogMother() {
    }

    public static MetricLog.MetricLogBuilder builder(Long taskRunId) {
        return MetricLog.builder()
            .taskRunId(taskRunId)
            .phaseName("RETROSPECTIVE_POSTMORTEM")
            .cognitivePhase(CognitivePhase.RETROSPECTIVE)
            .modelName("architect-gate")
            .promptTokens(500)
            .completionTokens(150)
            .costUsd(new BigDecimal("0.001200"))
            .cacheHit(false)
            .retrievedAdrs("ADR-017")
            .createdAt(Instant.parse("2026-12-15T12:00:00Z"));
    }

    public static MetricLog retrospective(Long taskRunId) {
        return builder(taskRunId).build();
    }
}
