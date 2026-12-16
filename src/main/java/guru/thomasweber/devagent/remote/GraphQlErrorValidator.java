package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.databind.JsonNode;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Inspects GraphQL response envelopes and raises secret-scrubbed {@link RemoteException}
 * instances when top-level {@code errors} arrays are present (ADR-008, ADR-015).
 */
@RegisterForReflection
public final class GraphQlErrorValidator {

    private GraphQlErrorValidator() {}

    public static void validateNoGraphQlErrors(
        JsonNode response,
        String action,
        SecretRedactionFilter secretFilter
    ) {
        JsonNode errors = response.path("errors");
        if (errors.isArray() && !errors.isEmpty()) {
            throw new RemoteException(
                "GraphQL error attempting to " + action + ": " + secretFilter.sanitize(errors.toString()).value()
            );
        }
    }
}
