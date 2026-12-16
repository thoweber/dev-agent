package guru.thomasweber.devagent.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pattern security validator, glob expander, and ignore-prefix matcher for {@link NioWorkspaceFileScanner}.
 */
final class WorkspacePatternValidator {

    private WorkspacePatternValidator() {}

    static void validatePattern(String pattern) {
        if (Objects.toString(pattern, "").isBlank()) {
            throw new SecurityException("Jailbreak attempt: pattern cannot be null or blank");
        }
        String normalized = pattern.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[a-zA-Z]:/.*")) {
            throw new SecurityException("Jailbreak attempt: absolute pattern not allowed: " + pattern);
        }
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        if (isWindows && normalized.matches("^[a-zA-Z]:.*")) {
            throw new SecurityException("Jailbreak attempt: drive-relative pattern not allowed on Windows: " + pattern);
        }
        for (String segment : normalized.split("/")) {
            if ("..".equals(segment)) {
                throw new SecurityException("Jailbreak attempt: Traversal detected: " + pattern);
            }
        }
    }

    static List<String> expandZeroLevelDoubleStarPatterns(String pattern) {
        List<String> results = new ArrayList<>();
        results.add(pattern);
        int idx = pattern.indexOf("**/");
        if (idx >= 0) {
            String withoutDoubleStar = pattern.substring(0, idx) + pattern.substring(idx + 3);
            results.addAll(expandZeroLevelDoubleStarPatterns(withoutDoubleStar));
        }
        return results.stream().distinct().toList();
    }

    static int findFirstWildcard(String str) {
        int star = str.indexOf('*');
        int q = str.indexOf('?');
        if (star >= 0 && q >= 0) {
            return Math.min(star, q);
        }
        if (star >= 0) {
            return star;
        }
        return q;
    }

    static boolean isIgnored(Path root, Path target, Set<String> ignorePrefixes) {
        if (root.equals(target)) {
            return false;
        }
        String relStr = root.relativize(target).toString().replace('\\', '/');
        for (String prefix : ignorePrefixes) {
            String normPrefix = prefix.replace('\\', '/');
            if (relStr.equals(normPrefix) || relStr.startsWith(normPrefix + "/")) {
                return true;
            }
        }
        return false;
    }

    static void validateNotSymbolicLink(Path path) {
        if (Files.isSymbolicLink(path)) {
            throw new SecurityException("Jailbreak attempt: Symbolic links are forbidden for repository paths: " + path);
        }
    }
}
