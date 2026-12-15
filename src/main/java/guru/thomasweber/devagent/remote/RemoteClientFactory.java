package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.rest.client.reactive.QuarkusRestClientBuilder;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.net.URI;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Factory creating validated Quarkus declarative REST and GraphQL clients for GitHub and
 * SonarCloud endpoints with timeout and TLS safety enforcement (ADR-014, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class RemoteClientFactory {

    private static final int CONNECT_TIMEOUT_SECONDS = 10;
    private static final int READ_TIMEOUT_SECONDS = 30;

    private final SecretRedactionFilter secretFilter;
    private final RemoteEndpointValidator endpointValidator;

    @Inject
    public RemoteClientFactory(SecretRedactionFilter secretFilter, RemoteEndpointValidator endpointValidator) {
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
        this.endpointValidator = Objects.requireNonNullElseGet(endpointValidator, RemoteEndpointValidator::new);
    }

    public RemoteClientFactory(SecretRedactionFilter secretFilter) {
        this(secretFilter, new RemoteEndpointValidator());
    }

    public RemoteClientFactory() {
        this(new SecretRedactionFilter(), new RemoteEndpointValidator());
    }

    public GitHubRestClient createGitHubRestClient(String apiBaseUrl) {
        return buildClient(GitHubRestClient.class, apiBaseUrl, true);
    }

    public GitHubRestClient createNoRedirectGitHubRestClient(String apiBaseUrl) {
        return buildClient(GitHubRestClient.class, apiBaseUrl, false);
    }

    public GitHubGraphQlClient createGitHubGraphQlClient(String graphqlUrl) {
        return buildClient(GitHubGraphQlClient.class, graphqlUrl, true);
    }

    public SonarCloudRestClient createSonarCloudRestClient(String hostUrl) {
        return buildClient(SonarCloudRestClient.class, hostUrl, true);
    }

    public OsvRestClient createOsvRestClient(String baseUrl) {
        return buildClient(OsvRestClient.class, baseUrl, true);
    }

    private <T> T buildClient(Class<T> clientType, String baseUrl, boolean followRedirects) {
        URI validated = endpointValidator.validateEndpointUri(baseUrl);
        try {
            return QuarkusRestClientBuilder.newBuilder()
                .baseUri(validated)
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .followRedirects(followRedirects)
                .build(clientType);
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw new RemoteException("Failed to initialize REST client for " + redact(baseUrl), e);
        }
    }

    private String redact(String raw) {
        return secretFilter.sanitize(raw).value();
    }
}
