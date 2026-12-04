package guru.thomasweber.devagent.remote;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static java.util.Objects.isNull;

/**
 * Formats outbound HTTP Authorization headers for GitHub Bearer and SonarCloud Basic tokens (ADR-015).
 */
@RegisterForReflection
public final class RemoteAuthHeaders {

    private RemoteAuthHeaders() {}

    public static String formatBearerAuth(String token) {
        if (isNull(token) || token.isBlank()) {
            return null;
        }
        return "Bearer " + token.trim();
    }

    public static String formatSonarBasicAuth(String token) {
        if (isNull(token) || token.isBlank()) {
            return null;
        }
        String raw = token.trim() + ":";
        return "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }
}
