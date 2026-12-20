package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure-Java conservative token-to-USD estimator enabling {@code max-task-cost-usd}
 * enforcement across all cognitive phases when providers omit billing totals (ADR-014).
 */
@RegisterForReflection
public final class ModelCostEstimator {

    private static final BigDecimal ONE_MILLION = BigDecimal.valueOf(1_000_000L);
    private static final BigDecimal FLASH_INPUT_PER_M = new BigDecimal("0.30");
    private static final BigDecimal FLASH_OUTPUT_PER_M = new BigDecimal("2.50");
    private static final BigDecimal PRO_INPUT_PER_M = new BigDecimal("1.25");
    private static final BigDecimal PRO_OUTPUT_PER_M = new BigDecimal("10.00");
    private static final BigDecimal SONNET_INPUT_PER_M = new BigDecimal("3.00");
    private static final BigDecimal SONNET_OUTPUT_PER_M = new BigDecimal("15.00");
    private static final BigDecimal OPUS_INPUT_PER_M = new BigDecimal("15.00");
    private static final BigDecimal OPUS_OUTPUT_PER_M = new BigDecimal("75.00");
    private static final BigDecimal DEFAULT_INPUT_PER_M = new BigDecimal("1.00");
    private static final BigDecimal DEFAULT_OUTPUT_PER_M = new BigDecimal("4.00");
    private static final Pattern PRO_TOKEN_PATTERN = Pattern.compile("(^|[^a-z0-9])pro([^a-z0-9]|$)");

    private ModelCostEstimator() {
    }

    public static BigDecimal estimateUsd(String modelName, int promptTokens, int completionTokens) {
        int safePrompt = Math.max(0, promptTokens);
        int safeCompletion = Math.max(0, completionTokens);
        if (safePrompt == 0 && safeCompletion == 0) {
            return BigDecimal.ZERO;
        }
        String normalized = modelName.toLowerCase(Locale.ROOT);
        BigDecimal inputRate = DEFAULT_INPUT_PER_M;
        BigDecimal outputRate = DEFAULT_OUTPUT_PER_M;
        if (normalized.contains("flash")) {
            inputRate = FLASH_INPUT_PER_M;
            outputRate = FLASH_OUTPUT_PER_M;
        } else if (normalized.contains("opus")) {
            inputRate = OPUS_INPUT_PER_M;
            outputRate = OPUS_OUTPUT_PER_M;
        } else if (normalized.contains("sonnet") || normalized.contains("claude")) {
            inputRate = SONNET_INPUT_PER_M;
            outputRate = SONNET_OUTPUT_PER_M;
        } else if (PRO_TOKEN_PATTERN.matcher(normalized).find()) {
            inputRate = PRO_INPUT_PER_M;
            outputRate = PRO_OUTPUT_PER_M;
        }
        BigDecimal inputCost = inputRate.multiply(BigDecimal.valueOf(safePrompt));
        BigDecimal outputCost = outputRate.multiply(BigDecimal.valueOf(safeCompletion));
        return inputCost.add(outputCost).divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
    }
}
