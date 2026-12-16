package guru.thomasweber.devagent.workspace;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.nonNull;

/**
 * Strongly-typed, canonical value object encapsulating a verified in-jail repository path.
 * Guarantees that the path physically resides within the repository root, rejects directory
 * traversal attempts, prohibits writes through symbolic links, and protects internal structures.
 */
@RegisterForReflection
public record RepoPath(Path path, Path root) {

    public RepoPath {
        Objects.requireNonNull(path, "path must not be null");
        Objects.requireNonNull(root, "root must not be null");

        validateNoTraversal(path);

        try {
            Path realRoot = root.toRealPath();
            Path normRoot = root.toAbsolutePath().normalize();
            Path absoluteCandidate;
            if (path.isAbsolute()) {
                Path normPath = path.normalize();
                if (normPath.startsWith(normRoot)) {
                    Path rel = normRoot.relativize(normPath);
                    absoluteCandidate = realRoot.resolve(rel).normalize();
                } else {
                    absoluteCandidate = normPath;
                }
            } else {
                absoluteCandidate = realRoot.resolve(path).normalize();
            }

            validateNoAncestorSymlinks(absoluteCandidate, realRoot, path);
            Path canonicalCandidate = resolveCanonicalCandidate(absoluteCandidate);

            if (!canonicalCandidate.startsWith(realRoot)) {
                throw new SecurityException("Jailbreak attempt: Path resolves outside root: " + path);
            }

            validateProtectedLocations(canonicalCandidate, realRoot);

            path = canonicalCandidate;
            root = realRoot;
        } catch (IOException e) {
            throw new SecurityException("Failed to resolve physical canonical path for: " + path, e);
        }
    }

    private static void validateNoTraversal(Path path) {
        for (Path segment : path) {
            if (segment.toString().equals("..")) {
                throw new SecurityException("Jailbreak attempt: Traversal detected: " + path);
            }
        }
    }

    private static void validateNoAncestorSymlinks(Path candidate, Path realRoot, Path originalPath) {
        Path curr = candidate;
        while (nonNull(curr) && !curr.equals(realRoot)) {
            if (Files.isSymbolicLink(curr)) {
                throw new SecurityException("Jailbreak attempt: Symbolic links are forbidden for repository paths: " + originalPath);
            }
            curr = curr.getParent();
        }
    }

    private static Path resolveCanonicalCandidate(Path candidate) throws IOException {
        if (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            return candidate.toRealPath(LinkOption.NOFOLLOW_LINKS);
        }
        return resolveMissingCandidate(candidate);
    }

    private static Path resolveMissingCandidate(Path candidate) throws IOException {
        Optional<Path> existingParentOpt = findExistingAncestor(candidate);
        if (existingParentOpt.isEmpty()) {
            return candidate;
        }
        Path existingParent = existingParentOpt.get();
        Path realParent = existingParent.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path relativeRemainder = existingParent.relativize(candidate);
        return realParent.resolve(relativeRemainder).normalize();
    }

    private static Optional<Path> findExistingAncestor(Path p) {
        Path ancestor = p.getParent();
        while (nonNull(ancestor) && !Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.getParent();
        }
        return Optional.ofNullable(ancestor);
    }

    private static void validateProtectedLocations(Path canonicalCandidate, Path realRoot) {
        Path relative = realRoot.relativize(canonicalCandidate);
        String relStr = relative.toString().replace('\\', '/');
        if (relStr.equals(".git") || relStr.startsWith(".git/")) {
            throw new SecurityException("Protected location: modification of .git directory is forbidden: " + canonicalCandidate);
        }

        String userHome = System.getProperty("user.home");
        if (nonNull(userHome) && !userHome.isBlank()) {
            Path globalConfig = PathGuard.toRealOrNormalized(Path.of(userHome, ".config", "dev-agent"));
            if (canonicalCandidate.startsWith(globalConfig)) {
                throw new SecurityException("Protected location: modification of user global configuration is forbidden: " + canonicalCandidate);
            }
            Path localBin = PathGuard.toRealOrNormalized(Path.of(userHome, ".local", "bin", "dev-agent"));
            if (canonicalCandidate.equals(localBin)) {
                throw new SecurityException("Protected location: modification of CLI binary is forbidden: " + canonicalCandidate);
            }
        }
    }

    public RepoPath resolve(String relativePath) {
        Objects.requireNonNull(relativePath, "relativePath must not be null");
        return of(this.path.resolve(relativePath), this.root);
    }

    public static RepoPath of(Path candidatePath, Path root) {
        return new RepoPath(candidatePath, root);
    }

    public Path toPath() {
        return path;
    }

    public Path relativize() {
        return root.relativize(path);
    }
}
