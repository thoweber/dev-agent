package guru.thomasweber.devagent.workspace;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Normalizes Git remote URLs (HTTPS, SSH, SCP-style, IPv6, and local paths) into
 * credential-scrubbed {@code host/namespace/repo} coordinates for {@link ProjectIdResolver}.
 */
final class GitRemoteUrlNormalizer {

    private static final Pattern SCP_PATTERN = Pattern.compile("^(?:[\\w.-]+@)?([\\w.-]+):(.+)$");
    private static final String UNKNOWN_COORDINATE = "unknown";

    private GitRemoteUrlNormalizer() {}

    static String normalize(String remoteUrl) {
        if (remoteUrl.isBlank()) {
            return UNKNOWN_COORDINATE;
        }
        String clean = remoteUrl.trim();
        if (isWindowsDrivePath(clean)) {
            return cleanPath(clean);
        }
        Optional<HostAndPath> parsed = parseHostAndPath(clean);
        if (parsed.isPresent()) {
            return parsed.get().host().toLowerCase(Locale.ROOT) + "/" + cleanPath(parsed.get().path());
        }
        return cleanPath(clean);
    }

    private record HostAndPath(String host, String path) {}

    private static Optional<HostAndPath> parseHostAndPath(String clean) {
        if (clean.contains("://")) {
            return parseUriAuthorityAndPath(clean);
        }
        Matcher scpMatcher = SCP_PATTERN.matcher(clean);
        if (scpMatcher.matches()) {
            return Optional.of(new HostAndPath(scpMatcher.group(1), scpMatcher.group(2)));
        }
        return parseUriAuthorityAndPath("https://" + clean);
    }

    private static Optional<HostAndPath> parseUriAuthorityAndPath(String candidateUri) {
        int schemeIdx = candidateUri.indexOf("://");
        if (schemeIdx < 0) {
            return Optional.empty();
        }
        String scheme = candidateUri.substring(0, schemeIdx);
        String remainder = candidateUri.substring(schemeIdx + 3);
        int slashIdx = remainder.indexOf('/');
        if (slashIdx <= 0 || slashIdx == remainder.length() - 1) {
            return Optional.empty();
        }
        String authority = remainder.substring(0, slashIdx);
        int atIdx = authority.lastIndexOf('@');
        if (atIdx >= 0) {
            authority = authority.substring(atIdx + 1);
        }
        if (authority.endsWith(":")) {
            return Optional.empty();
        }
        String sanitized = scheme + "://" + authority + remainder.substring(slashIdx);
        try {
            URI uri = new URI(sanitized);
            String host = uri.getHost();
            if (isNull(host) || host.isBlank()) {
                host = extractHostFromAuthority(authority);
            }
            String path = uri.getRawPath();
            if (nonNull(host) && !host.isBlank() && nonNull(path) && path.length() > 1) {
                return Optional.of(new HostAndPath(host, path));
            }
            return Optional.empty();
        } catch (URISyntaxException _) {
            return Optional.empty();
        }
    }

    private static String extractHostFromAuthority(String authority) {
        if (authority.startsWith("[")) {
            int closeBracket = authority.indexOf(']');
            return closeBracket > 0 ? authority.substring(0, closeBracket + 1) : "";
        }
        int colonIdx = authority.indexOf(':');
        if (colonIdx < 0) {
            return authority;
        }
        String port = authority.substring(colonIdx + 1);
        if (port.isEmpty() || !port.chars().allMatch(Character::isDigit)) {
            return "";
        }
        return authority.substring(0, colonIdx);
    }

    private static boolean isWindowsDrivePath(String path) {
        return path.length() >= 2 && Character.isLetter(path.charAt(0)) && path.charAt(1) == ':';
    }

    private static String cleanPath(String rawPath) {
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
}
