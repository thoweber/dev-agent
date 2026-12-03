package guru.thomasweber.devagent.tool;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import guru.thomasweber.devagent.workspace.PathGuard;
import guru.thomasweber.devagent.workspace.RepoPath;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import guru.thomasweber.devagent.workspace.WorkspaceException;
import guru.thomasweber.devagent.workspace.WorkspaceJailValidator;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import static java.util.Objects.isNull;

/**
 * LangChain4j workspace file tools strictly sandboxed inside {@link WorkspaceJailValidator}
 * and consuming strongly-typed {@link RepoPath} for all write sinks (ADR-003, ADR-008).
 */
@ApplicationScoped
public class CodeWorkspaceTools {

    private static final ScopedValue<Boolean> REMOTE_REMEDIATION_ACTIVE = ScopedValue.newInstance();
    private static final int DEFAULT_MAX_LIST_RESULTS = 200;
    private static final Set<String> IGNORED_DIRS = Set.of(
        ".git",
        "target",
        "target-agent",
        ".cache-agent",
        "node_modules"
    );
    private static final Set<String> PROTECTED_WRAPPER_FILES = Set.of(
        "mvnw",
        "mvnw.cmd",
        "mvnw.bat",
        "gradlew",
        "gradlew.bat"
    );

    private final WorkspaceContextResolver contextResolver;

    @Inject
    public CodeWorkspaceTools(WorkspaceContextResolver contextResolver) {
        this.contextResolver = Objects.requireNonNullElseGet(contextResolver, WorkspaceContextResolver::new);
    }

    public CodeWorkspaceTools() {
        this(new WorkspaceContextResolver());
    }

    public static <T> T runInRemoteRemediationScope(Supplier<T> action) {
        return ScopedValue.where(REMOTE_REMEDIATION_ACTIVE, Boolean.TRUE).call(action::get);
    }

    @Tool("Read a regular file inside the active workspace jail without altering source code")
    public String readWorkspaceFile(@P("Relative file path inside the workspace") String relativePath) {
        WorkspaceJailValidator jail = contextResolver.getJailValidator();
        Path resolved = jail.validateAndResolve(relativePath);
        if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceException("File does not exist or is not a regular file: " + relativePath);
        }
        try {
            return PathGuard.readRegularFileBounded(resolved, PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
        } catch (IOException e) {
            throw new WorkspaceException("Failed to read workspace file: " + relativePath, e);
        }
    }

    @Tool("Replace an exact unambiguous snippet inside an existing workspace file")
    public String replaceInWorkspaceFile(
        @P("Relative file path inside the workspace") String relativePath,
        @P("Exact existing snippet to replace") String targetSnippet,
        @P("Replacement snippet") String replacementSnippet
    ) {
        if (isNull(targetSnippet) || targetSnippet.isEmpty()) {
            throw new WorkspaceException("Target snippet must not be null or empty");
        }
        WorkspaceJailValidator jail = contextResolver.getJailValidator();
        RepoPath repoPath = jail.validateForWrite(relativePath);
        validateRemediationWriteScope(repoPath);
        if (!Files.isRegularFile(repoPath.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceException("Target file does not exist: " + relativePath);
        }
        try {
            String original = PathGuard.readRegularFileBounded(repoPath.toPath(), PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
            int firstIdx = original.indexOf(targetSnippet);
            if (firstIdx < 0) {
                throw new WorkspaceException("Target snippet not found in " + relativePath);
            }
            int secondIdx = original.indexOf(targetSnippet, firstIdx + targetSnippet.length());
            if (secondIdx >= 0) {
                throw new WorkspaceException("Target snippet matched multiple locations in " + relativePath);
            }
            String safeReplacement = Objects.requireNonNullElse(replacementSnippet, "");
            String updated = original.substring(0, firstIdx)
                + safeReplacement
                + original.substring(firstIdx + targetSnippet.length());
            PathGuard.writeOwnerOnlyAtomically(repoPath.toPath(), updated);
            return "Updated " + repoPath.relativize();
        } catch (IOException e) {
            throw new WorkspaceException("Failed to update workspace file: " + relativePath, e);
        }
    }

    @Tool("Write or create a file inside the active workspace jail")
    public String writeWorkspaceFile(
        @P("Relative file path inside the workspace") String relativePath,
        @P("Complete file content to write") String content
    ) {
        WorkspaceJailValidator jail = contextResolver.getJailValidator();
        RepoPath repoPath = jail.validateForWrite(relativePath);
        validateRemediationWriteScope(repoPath);
        try {
            PathGuard.writeOwnerOnlyAtomically(repoPath.toPath(), Objects.requireNonNullElse(content, ""));
            return "Wrote " + repoPath.relativize();
        } catch (IOException e) {
            throw new WorkspaceException("Failed to write workspace file: " + relativePath, e);
        }
    }

    @Tool("List regular files under a relative workspace directory")
    public List<String> listWorkspaceFiles(
        @P("Relative directory path, or '.' for workspace root") String relativeDir,
        @P("Maximum number of file paths to return") int maxResults
    ) {
        String effectiveDir = Objects.requireNonNullElse(relativeDir, ".");
        if (effectiveDir.isBlank()) {
            effectiveDir = ".";
        }
        int computedLimit = DEFAULT_MAX_LIST_RESULTS;
        if (maxResults > 0) {
            computedLimit = Math.min(maxResults, DEFAULT_MAX_LIST_RESULTS);
        }
        final int limit = computedLimit;
        WorkspaceJailValidator jail = contextResolver.getJailValidator();
        Path root = PathGuard.toRealOrNormalized(jail.getActiveWorkingRoot());
        Path startDir = jail.validateAndResolve(effectiveDir);
        if (!Files.isDirectory(startDir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<String> files = new ArrayList<>();
        try {
            Files.walkFileTree(startDir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    Path fileName = dir.getFileName();
                    if (!dir.equals(root) && IGNORED_DIRS.contains(fileName.toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                        return FileVisitResult.CONTINUE;
                    }
                    files.add(root.relativize(file).toString().replace('\\', '/'));
                    if (files.size() >= limit) {
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new WorkspaceException("Failed to list workspace files under " + effectiveDir, e);
        }
        Collections.sort(files);
        return Collections.unmodifiableList(files);
    }

    private static void validateRemediationWriteScope(RepoPath repoPath) {
        if (!Boolean.TRUE.equals(REMOTE_REMEDIATION_ACTIVE.orElse(Boolean.FALSE))) {
            return;
        }
        String normalized = repoPath.relativize().toString().replace('\\', '/').toLowerCase(Locale.ROOT);
        if (normalized.startsWith(".github/")
            || ".github".equals(normalized)
            || normalized.startsWith(".agents/")
            || ".agents".equals(normalized)
            || PROTECTED_WRAPPER_FILES.contains(normalized)) {
            throw new SecurityException("Refusing modification to protected automation or wrapper path during remote remediation: " + repoPath.relativize());
        }
    }
}
