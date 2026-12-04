package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.isNull;

/**
 * Parses human-readable YAML duration expressions (e.g. {@code 20m}, {@code 45s}, {@code 500ms}, {@code PT30S}).
 */
@RegisterForReflection
public final class DeliveryDuration {

    private static final Pattern SHORT_DURATION = Pattern.compile("^(\\d+)\\s*(ms|s|m|h)$", Pattern.CASE_INSENSITIVE);

    private DeliveryDuration() {}

    public static Duration parse(String raw, Duration fallback) {
        if (isNull(raw) || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim();
        Matcher matcher = SHORT_DURATION.matcher(trimmed);
        if (matcher.matches()) {
            long value = Long.parseLong(matcher.group(1));
            String unit = matcher.group(2).toLowerCase(Locale.ROOT);
            Duration parsed = switch (unit) {
                case "ms" -> Duration.ofMillis(value);
                case "s" -> Duration.ofSeconds(value);
                case "m" -> Duration.ofMinutes(value);
                case "h" -> Duration.ofHours(value);
                default -> throw new IllegalArgumentException("Unsupported duration unit: " + unit);
            };
            return requirePositive(parsed, trimmed);
        }
        try {
            return requirePositive(Duration.parse(trimmed), trimmed);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid duration expression: " + trimmed, e);
        }
    }

    private static Duration requirePositive(Duration duration, String raw) {
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("Invalid duration (must be positive): " + raw);
        }
        return duration;
    }
}
