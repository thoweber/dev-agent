package guru.thomasweber.devagent.entity;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@QuarkusTest
class MetricLogEntityIT {

    @BeforeEach
    void cleanMetrics() {
        QuarkusTransaction.requiringNew().run(MetricLogEntityIT::deleteAllMetrics);
    }

    private static void deleteAllMetrics() {
        MetricLogEntity.deleteAll();
    }

    @Test
    @DisplayName("Given valid MetricLogEntity - when persisted via QuarkusTransaction - then saves and retrieves telemetry fields cleanly")
    void givenValidMetricLogEntity_whenPersisted_thenRetrievesExactFields() {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");

        Long persistedId = QuarkusTransaction.requiringNew().call(() -> {
            MetricLogEntity metric = new MetricLogEntity();
            metric.taskRunId = 42L;
            metric.phaseName = "SONAR_REMEDIATION";
            metric.modelName = "gemini-2.5-pro";
            metric.promptTokens = 1200;
            metric.completionTokens = 350;
            metric.costUsd = new BigDecimal("0.012345");
            metric.cacheHit = true;
            metric.retrievedAdrs = "ADR-014,ADR-015";
            metric.createdAt = now;
            metric.persist();
            return metric.id;
        });

        MetricLogEntity loaded = QuarkusTransaction.requiringNew().call(() -> MetricLogEntity.findById(persistedId));
        assertThat(loaded).isNotNull();
        assertThat(loaded.taskRunId).isEqualTo(42L);
        assertThat(loaded.phaseName).isEqualTo("SONAR_REMEDIATION");
        assertThat(loaded.modelName).isEqualTo("gemini-2.5-pro");
        assertThat(loaded.promptTokens).isEqualTo(1200);
        assertThat(loaded.completionTokens).isEqualTo(350);
        assertThat(loaded.costUsd).isEqualByComparingTo("0.012345");
        assertThat(loaded.cacheHit).isTrue();
        assertThat(loaded.retrievedAdrs).isEqualTo("ADR-014,ADR-015");
        assertThat(loaded.createdAt).isEqualTo(now);
    }

    @Test
    @DisplayName("Given MetricLogEntity missing non-nullable phaseName - when persisted - then database constraint fails")
    void givenMissingRequiredColumn_whenPersisted_thenRejectsWithPersistenceException() {
        assertThatThrownBy(MetricLogEntityIT::runInvalidMetricTx)
            .isInstanceOf(RuntimeException.class);
    }

    private static void runInvalidMetricTx() {
        QuarkusTransaction.requiringNew().run(MetricLogEntityIT::persistInvalidMetric);
    }

    private static void persistInvalidMetric() {
        MetricLogEntity invalid = new MetricLogEntity();
        invalid.taskRunId = 99L;
        invalid.modelName = "gemini-2.5-flash";
        invalid.createdAt = Instant.now();
        invalid.persistAndFlush();
    }
}
