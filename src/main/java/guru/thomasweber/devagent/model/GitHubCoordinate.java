package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

/**
 * Normalized GitHub repository coordinate and resolved API endpoints.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record GitHubCoordinate(
    String host,
    String owner,
    String repo,
    String apiBaseUrl,
    String graphqlUrl
) {
}
