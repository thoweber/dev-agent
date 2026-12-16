package guru.thomasweber.devagent.workspace;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Shared path canonicalization, bounded no-follow reads, owner-only atomic file writes,
 * and deterministic automation/workflow path policy checks.
 */
public final class PathGuard {

    public static final int DEFAULT_MAX_TEXT_FILE_BYTES = 1_048_576;
    private static final Set<String> PROTECTED_AUTOMATION_DIRS = Set.of(
        ".git",
        ".github",
        ".agents",
        ".mvn",
        "gradle",
        ".husky",
        ".circleci"
    );
    private static final Set<String> PROTECTED_AUTOMATION_FILES = Set.of(
        "mvnw",
        "mvnw.cmd",
        "mvnw.bat",
        "gradlew",
        "gradlew.bat",
        ".gitlab-ci.yml"
    );

    private PathGuard() {
    }

    public static boolean isProtectedAutomationPath(String relativePath) {
        if (isNull(relativePath) || relativePath.isBlank()) {
            return false;
        }
        String normalized = relativePath.trim().replace('\\', '/').toLowerCase(Locale.ROOT);
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (PROTECTED_AUTOMATION_FILES.contains(normalized)) {
            return true;
        }
        for (String protectedDir : PROTECTED_AUTOMATION_DIRS) {
            if (protectedDir.equals(normalized) || normalized.startsWith(protectedDir + "/")) {
                return true;
            }
        }
        return false;
    }

    public static Path toRealOrNormalized(Path path) {
        Objects.requireNonNull(path, "path must not be null");
        try {
            return path.toRealPath();
        } catch (IOException _) {
            return path.toAbsolutePath().normalize();
        }
    }

    public static String readRegularFileBounded(Path file, int maxBytes) throws IOException {
        if (isNull(file)) {
            throw new IllegalArgumentException("file must not be null");
        }
        if (Files.isSymbolicLink(file)) {
            throw new SecurityException("Refusing to read through symbolic link: " + file);
        }
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = in.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new SecurityException("File exceeds maximum allowed size (" + maxBytes + " bytes): " + file);
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    public static Path createOwnerOnlyTempFile(String prefix, String suffix) throws IOException {
        return createOwnerOnlyTempFile(Path.of(System.getProperty("java.io.tmpdir")), prefix, suffix);
    }

    public static Path createOwnerOnlyTempFile(Path parent, String prefix, String suffix) throws IOException {
        Objects.requireNonNull(parent, "parent must not be null");
        try {
            FileAttribute<Set<PosixFilePermission>> attr = PosixFilePermissions.asFileAttribute(
                EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
            );
            return Files.createTempFile(parent, prefix, suffix, attr);
        } catch (UnsupportedOperationException _) {
            return Files.createTempFile(parent, prefix, suffix);
        }
    }

    public static void writeOwnerOnlyAtomically(Path target, String content) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (nonNull(parent)) {
            Files.createDirectories(parent);
        }
        Path effectiveParent = Objects.requireNonNullElseGet(parent, () -> Path.of("."));
        String filePrefix = Objects.toString(normalized.getFileName(), "file") + "-";
        Path tempFile = createOwnerOnlyTempFile(effectiveParent, filePrefix, ".tmp");
        try {
            Files.writeString(tempFile, content, StandardCharsets.UTF_8, LinkOption.NOFOLLOW_LINKS);
            moveAtomically(tempFile, target);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    public static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException _) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
