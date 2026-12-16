package guru.thomasweber.devagent.workspace;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import guru.thomasweber.devagent.model.ProjectId;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves a persistent, isolated project coordinate from Git remote configuration or workspace path.
 */
@ApplicationScoped
public class ProjectIdResolver {

    private static final Pattern SCP_PATTERN = Pattern.compile("^(?:[\\w.-]+@)?([\\w.-]+):(.+)$");
    private static final String UNKNOWN_COORDINATE = "unknown";

    private final WorkspaceContextResolver workspaceResolver;
    private final SubprocessExecutor subprocessExecutor;

    @Inject
    public ProjectIdResolver(WorkspaceContextResolver workspaceResolver, SubprocessExecutor subprocessExecutor) {
        this.workspaceResolver = workspaceResolver;
        this.subprocessExecutor = subprocessExecutor;
    }

    public ProjectIdResolver(WorkspaceContextResolver workspaceResolver) {
        this(workspaceResolver, new SubprocessExecutor());
    }

    public ProjectIdResolver() {
        this(new WorkspaceContextResolver(), new SubprocessExecutor());
    }

    public ProjectId resolveProjectId() {
        return resolveForPath(workspaceResolver.resolveRepoRoot());
    }

    public ProjectId resolveForPath(Path rootPath) {
        String coordinate = resolveCoordinate(rootPath);
        return ProjectId.fromCoordinate(coordinate);
    }

    public String resolveCoordinate() {
        return resolveCoordinate(workspaceResolver.resolveRepoRoot());
    }

    public String resolveCoordinate(Path rootPath) {
        Objects.requireNonNull(rootPath, "rootPath must not be null");
        Optional<String> remote = probeGitRemote(rootPath);
        if (remote.isPresent() && !remote.get().isBlank()) {
            return normalizeRemote(remote.get());
        }
        return computeLocalFallback(rootPath);
    }

    public String normalizeRemote(String remoteUrl) {
        Objects.requireNonNull(remoteUrl, "remoteUrl must not be null");
        if (remoteUrl.isBlank()) {
            return UNKNOWN_COORDINATE;
        }
        String clean = remoteUrl.trim();
        Optional<HostAndPath> parsed = parseHostAndPath(clean);
        if (parsed.isPresent()) {
            String host = parsed.get().host().toLowerCase(Locale.ROOT);
            String path = cleanPath(parsed.get().path());
            return host + "/" + path;
        }

        return cleanPath(clean);
    }

    private record HostAndPath(String host, String path) {}

    private Optional<HostAndPath> parseHostAndPath(String clean) {
        if (isWindowsDrivePath(clean)) {
            return Optional.empty();
        }
        int schemeIdx = clean.indexOf("://");
        if (schemeIdx < 0) {
            Matcher scpMatcher = SCP_PATTERN.matcher(clean);
            if (scpMatcher.matches()) {
                return Optional.of(new HostAndPath(scpMatcher.group(1), scpMatcher.group(2)));
            }
            return parseUrlAuthorityAndPath(clean);
        }
        String scheme = clean.substring(0, schemeIdx);
        if (!isValidScheme(scheme)) {
            return Optional.empty();
        }
        return parseUrlAuthorityAndPath(clean.substring(schemeIdx + 3));
    }

    private static boolean isValidScheme(String scheme) {
        if (scheme.isEmpty() || !Character.isLetter(scheme.charAt(0))) {
            return false;
        }
        for (int i = 1; i < scheme.length(); i++) {
            char c = scheme.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '+' && c != '-' && c != '.') {
                return false;
            }
        }
        return true;
    }

    private static Optional<HostAndPath> parseUrlAuthorityAndPath(String remainder) {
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
        Optional<String> host = extractHost(hostPort);
        if (host.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new HostAndPath(host.get(), path));
    }

    private static Optional<String> extractHost(String hostPort) {
        if (hostPort.isEmpty()) {
            return Optional.empty();
        }
        if (hostPort.startsWith("[")) {
            int closeBracket = hostPort.indexOf(']');
            if (closeBracket <= 1) {
                return Optional.empty();
            }
            String ipv6 = hostPort.substring(0, closeBracket + 1);
            String after = hostPort.substring(closeBracket + 1);
            if (after.isEmpty() || isValidPortSuffix(after)) {
                return Optional.of(ipv6);
            }
            return Optional.empty();
        }
        int colonIdx = hostPort.indexOf(':');
        if (colonIdx < 0) {
            return Optional.of(hostPort);
        }
        if (colonIdx == 0 || !isValidPortSuffix(hostPort.substring(colonIdx))) {
            return Optional.empty();
        }
        return Optional.of(hostPort.substring(0, colonIdx));
    }

    private static boolean isValidPortSuffix(String suffix) {
        if (suffix.length() < 2 || suffix.charAt(0) != ':') {
            return false;
        }
        for (int i = 1; i < suffix.length(); i++) {
            if (!Character.isDigit(suffix.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private boolean isWindowsDrivePath(String path) {
        return path.length() >= 2 && Character.isLetter(path.charAt(0)) && path.charAt(1) == ':';
    }

    private String cleanPath(String rawPath) {
        String p = rawPath;
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        if (p.toLowerCase(Locale.ROOT).endsWith(".git")) {
            p = p.substring(0, p.length() - 4);
        }
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    private Optional<String> probeGitRemote(Path rootPath) {
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "config", "--get", "remote.origin.url"),
            rootPath,
            Duration.ofSeconds(2)
        );
        if (result.isSuccess()) {
            String remote = result.stdOut().trim();
            if (remote.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(remote);
        }
        return Optional.empty();
    }

    private String computeLocalFallback(Path rootPath) {
        Path targetPath;
        try {
            targetPath = rootPath.toRealPath();
        } catch (IOException _) {
            targetPath = rootPath.toAbsolutePath().normalize();
        }
        return "local:" + targetPath;
    }
}
