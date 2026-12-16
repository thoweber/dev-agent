package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.core.Response;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;

/**
 * Safely downloads GitHub Actions job logs across cross-origin signed redirects while enforcing
 * SSRF/HTTPS URI validation, stripping Authorization headers on redirects, bounding streams at 10 MB,
 * and scrubbing credentials from error diagnostics (ADR-008, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class GitHubJobLogDownloader {

    private static final int CONNECT_TIMEOUT_SECONDS = 10;
    private static final int READ_TIMEOUT_SECONDS = 30;
    private static final int MAX_LOG_DOWNLOAD_BYTES = 10 * 1024 * 1024;

    private final RemoteClientFactory clientFactory;
    private final RemoteEndpointValidator endpointValidator;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public GitHubJobLogDownloader(
        RemoteClientFactory clientFactory,
        RemoteEndpointValidator endpointValidator,
        SecretRedactionFilter secretFilter
    ) {
        this.clientFactory = Objects.requireNonNullElseGet(clientFactory, RemoteClientFactory::new);
        this.endpointValidator = Objects.requireNonNullElseGet(endpointValidator, RemoteEndpointValidator::new);
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public GitHubJobLogDownloader() {
        this(new RemoteClientFactory(), new RemoteEndpointValidator(), new SecretRedactionFilter());
    }

    public String downloadJobLog(GitHubCoordinate coord, long jobId, String token) {
        GitHubRestClient client = clientFactory.createNoRedirectGitHubRestClient(coord.apiBaseUrl());
        return downloadJobLog(client, coord, jobId, token);
    }

    public String downloadJobLog(
        GitHubRestClient noRedirectClient,
        GitHubCoordinate coord,
        long jobId,
        String token
    ) {
        String authHeader = RemoteAuthHeaders.formatBearerAuth(token).orElse("");
        try (Response response = noRedirectClient.getJobLogs(authHeader, coord.owner(), coord.repo(), jobId)) {
            int status = response.getStatus();
            if (status >= 200 && status < 300) {
                return readBoundedEntity(response);
            }
            if (status >= 300 && status < 400) {
                String location = response.getHeaderString("Location");
                if (isNull(location) || location.isBlank()) {
                    throw new RemoteException("GitHub job log redirect missing Location header (HTTP " + status + ")");
                }
                return fetchUnauthenticatedSignedUrl(location);
            }
            String errBody = readBoundedEntity(response);
            throw new RemoteException(
                "GitHub job log request failed with HTTP " + status + ": " + redact(errBody)
            );
        } catch (RemoteException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new RemoteException(
                "Failed to download GitHub job log " + jobId + ": "
                    + redact(Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName())),
                e
            );
        }
    }

    private String fetchUnauthenticatedSignedUrl(String location) {
        URI targetUri = endpointValidator.validateRedirectUri(location);
        try (HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SECONDS))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()) {
            HttpRequest req = HttpRequest.newBuilder(targetUri)
                .timeout(Duration.ofSeconds(READ_TIMEOUT_SECONDS))
                .GET()
                .build();
            HttpResponse<InputStream> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new RemoteException("Signed job log download failed with HTTP " + resp.statusCode());
            }
            try (InputStream in = resp.body()) {
                return readBoundedStream(in);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RemoteException("Interrupted while downloading signed job log", e);
        } catch (IOException e) {
            throw new RemoteException(
                "Failed to read signed job log: "
                    + redact(Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName())),
                e
            );
        }
    }

    private static String readBoundedEntity(Response response) {
        if (!response.hasEntity()) {
            return "";
        }
        Object entity = response.getEntity();
        if (entity instanceof String str) {
            if (str.length() <= MAX_LOG_DOWNLOAD_BYTES) {
                return str;
            }
            return str.substring(0, MAX_LOG_DOWNLOAD_BYTES) + "\n... [truncated at 10 MB]";
        }
        Optional<InputStream> streamOpt = unwrapStream(response, entity);
        if (streamOpt.isEmpty()) {
            return "";
        }
        try (InputStream in = streamOpt.get()) {
            return readBoundedStream(in);
        } catch (IOException | RuntimeException _) {
            return "";
        }
    }

    private static String readBoundedStream(InputStream in) throws IOException {
        byte[] bytes = in.readNBytes(MAX_LOG_DOWNLOAD_BYTES);
        if (in.read() != -1) {
            return new String(bytes, StandardCharsets.UTF_8) + "\n... [truncated at 10 MB]";
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static Optional<InputStream> unwrapStream(Response response, Object entity) {
        if (entity instanceof InputStream stream) {
            return Optional.of(stream);
        }
        if (entity instanceof byte[] bytes) {
            return Optional.of(new ByteArrayInputStream(bytes));
        }
        try {
            return Optional.ofNullable(response.readEntity(InputStream.class));
        } catch (RuntimeException _) {
            return Optional.empty();
        }
    }

    private String redact(String raw) {
        if (raw.isBlank()) {
            return "";
        }
        return secretFilter.sanitize(raw).value();
    }
}
