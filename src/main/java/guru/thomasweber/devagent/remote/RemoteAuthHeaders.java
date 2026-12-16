package guru.thomasweber.devagent.remote;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;

/**
 * Formats outbound HTTP Authorization headers for GitHub Bearer and SonarCloud Basic tokens (ADR-015).
 */
@RegisterForReflection
public final class RemoteAuthHeaders {

    private RemoteAuthHeaders() {}

    public static Optional<String> formatBearerAuth(String token) {
        Objects.requireNonNull(token, "token must not be null");
        if (token.isBlank()) {
            return Optional.empty();
        }
        return Optional.of("Bearer " + token.trim());
    }

    public static Optional<String> formatSonarBasicAuth(String token) {
        Objects.requireNonNull(token, "token must not be null");
        if (token.isBlank()) {
            return Optional.empty();
        }
        String raw = token.trim() + ":";
        return Optional.of("Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8)));
    }
}
