package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.workspace.ProcessResult;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Resolves GitHub repository coordinates from the workspace Git {@code origin} remote URL
 * with explicit HTTPS/endpoint validation (ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class GitHubRemoteResolver {

    private static final String DEFAULT_GITHUB_API = "https://api.github.com";
    private static final Duration GIT_REMOTE_TIMEOUT = Duration.ofSeconds(5);
    private static final Pattern SCP_PATTERN = Pattern.compile("^(?:[\\w.-]+@)?([\\w.-]+):(.+)$");

    private final SubprocessExecutor subprocessExecutor;
    private final RemoteEndpointValidator endpointValidator;

    @Inject
    public GitHubRemoteResolver(
        SubprocessExecutor subprocessExecutor,
        RemoteEndpointValidator endpointValidator
    ) {
        this.subprocessExecutor = Objects.requireNonNullElseGet(subprocessExecutor, SubprocessExecutor::new);
        this.endpointValidator = Objects.requireNonNullElseGet(endpointValidator, RemoteEndpointValidator::new);
    }

    public GitHubRemoteResolver(SubprocessExecutor subprocessExecutor) {
        this(subprocessExecutor, new RemoteEndpointValidator());
    }

    public GitHubRemoteResolver() {
        this(new SubprocessExecutor(), new RemoteEndpointValidator());
    }

    public Optional<GitHubCoordinate> resolve(Path repoRoot, DevAgentConfig.DeliveryConfig.GithubConfig githubConfig) {
        if (isNull(repoRoot)) {
            return Optional.empty();
        }
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "config", "--get", "remote.origin.url"),
            repoRoot,
            GIT_REMOTE_TIMEOUT
        );
        if (!result.isSuccess() || isNull(result.stdOut()) || result.stdOut().isBlank()) {
            return Optional.empty();
        }
        return parseRemoteUrl(result.stdOut().trim(), githubConfig);
    }

    private Optional<GitHubCoordinate> parseRemoteUrl(
        String remoteUrl,
        DevAgentConfig.DeliveryConfig.GithubConfig githubConfig
    ) {
        Optional<HostAndPath> parsedOpt = extractHostAndPath(remoteUrl);
        if (parsedOpt.isEmpty()) {
            return Optional.empty();
        }
        HostAndPath parsed = parsedOpt.get();
        String cleanPath = stripGitSuffix(parsed.path());
        int slashIdx = cleanPath.indexOf('/');
        if (slashIdx <= 0 || slashIdx == cleanPath.length() - 1) {
            return Optional.empty();
        }
        String owner = cleanPath.substring(0, slashIdx);
        String repo = cleanPath.substring(slashIdx + 1);
        if (repo.contains("/")) {
            return Optional.empty();
        }

        String host = parsed.host().toLowerCase(Locale.ROOT);
        String configuredApi = DEFAULT_GITHUB_API;
        if (nonNull(githubConfig)) {
            configuredApi = trimTrailingSlash(githubConfig.apiBaseUrl());
        }
        boolean hasOverride = !DEFAULT_GITHUB_API.equalsIgnoreCase(configuredApi);

        String apiBaseUrl;
        String graphqlUrl;
        if (hasOverride) {
            endpointValidator.validateEndpointUri(configuredApi);
            apiBaseUrl = configuredApi;
            graphqlUrl = configuredApi + "/graphql";
        } else if ("github.com".equals(host)) {
            apiBaseUrl = DEFAULT_GITHUB_API;
            graphqlUrl = DEFAULT_GITHUB_API + "/graphql";
        } else {
            return Optional.empty();
        }

        return Optional.of(GitHubCoordinate.builder()
            .host(host)
            .owner(owner)
            .repo(repo)
            .apiBaseUrl(apiBaseUrl)
            .graphqlUrl(graphqlUrl)
            .build());
    }

    private record HostAndPath(String host, String path) {}

    private static Optional<HostAndPath> extractHostAndPath(String remoteUrl) {
        int schemeIdx = remoteUrl.indexOf("://");
        if (schemeIdx < 0) {
            Matcher scp = SCP_PATTERN.matcher(remoteUrl);
            if (scp.matches()) {
                return Optional.of(new HostAndPath(scp.group(1), scp.group(2)));
            }
            return Optional.empty();
        }
        String remainder = remoteUrl.substring(schemeIdx + 3);
        int slashIdx = remainder.indexOf('/');
        if (slashIdx <= 0 || slashIdx == remainder.length() - 1) {
            return Optional.empty();
        }
        String authority = remainder.substring(0, slashIdx);
        String path = remainder.substring(slashIdx + 1);
        int atIdx = authority.lastIndexOf('@');
        String hostPort = authority;
        if (atIdx >= 0) {
            hostPort = authority.substring(atIdx + 1);
        }
        int colonIdx = hostPort.indexOf(':');
        String host = hostPort;
        if (colonIdx > 0) {
            host = hostPort.substring(0, colonIdx);
        }
        if (host.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new HostAndPath(host, path));
    }

    private static String stripGitSuffix(String rawPath) {
        String clean = rawPath;
        while (clean.startsWith("/")) {
            clean = clean.substring(1);
        }
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        if (clean.toLowerCase(Locale.ROOT).endsWith(".git")) {
            clean = clean.substring(0, clean.length() - 4);
        }
        return clean;
    }

    private static String trimTrailingSlash(String url) {
        if (isNull(url) || url.isBlank()) {
            return DEFAULT_GITHUB_API;
        }
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
