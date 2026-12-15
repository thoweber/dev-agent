package guru.thomasweber.devagent.remote;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.quarkus.runtime.annotations.RegisterForReflection;

import java.util.List;
import java.util.Objects;

/**
 * Reflection-registered JSON DTOs for OSV.dev {@code /v1/querybatch} payloads (ADR-014, ADR-018).
 */
@RegisterForReflection
public final class OsvDtos {

    private OsvDtos() {
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PackageRef(
        String ecosystem,
        String name
    ) {
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QueryItem(
        @JsonProperty("package") PackageRef packageRef,
        String version
    ) {
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QueryBatchRequest(
        List<QueryItem> queries
    ) {
        public QueryBatchRequest {
            queries = List.copyOf(Objects.requireNonNullElse(queries, List.of()));
        }
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record VulnerabilityItem(
        String id,
        String summary,
        List<String> aliases
    ) {
        public VulnerabilityItem {
            aliases = List.copyOf(Objects.requireNonNullElse(aliases, List.of()));
        }
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QueryResult(
        List<VulnerabilityItem> vulns
    ) {
        public QueryResult {
            vulns = List.copyOf(Objects.requireNonNullElse(vulns, List.of()));
        }
    }

    @RegisterForReflection
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QueryBatchResponse(
        List<QueryResult> results
    ) {
        public QueryBatchResponse {
            results = List.copyOf(Objects.requireNonNullElse(results, List.of()));
        }
    }
}
