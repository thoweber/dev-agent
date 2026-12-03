package guru.thomasweber.devagent.remote;

import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import static java.util.Objects.nonNull;

/**
 * Resolves transient remote API credentials (GitHub and SonarCloud tokens) from environment
 * variables without persisting secrets (ADR-008, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class RemoteCredentialsResolver {

    private final Function<String, String> envLookup;

    @Inject
    public RemoteCredentialsResolver() {
        this(System::getenv);
    }

    public RemoteCredentialsResolver(Function<String, String> envLookup) {
        this.envLookup = Objects.requireNonNullElse(envLookup, System::getenv);
    }

    public Optional<String> resolveGitHubToken() {
        String primary = envLookup.apply("GITHUB_TOKEN");
        if (nonNull(primary) && !primary.isBlank()) {
            return Optional.of(primary.trim());
        }
        String fallback = envLookup.apply("GH_TOKEN");
        if (nonNull(fallback) && !fallback.isBlank()) {
            return Optional.of(fallback.trim());
        }
        return Optional.empty();
    }

    public Optional<String> resolveSonarToken() {
        String token = envLookup.apply("SONAR_TOKEN");
        if (nonNull(token) && !token.isBlank()) {
            return Optional.of(token.trim());
        }
        return Optional.empty();
    }
}
