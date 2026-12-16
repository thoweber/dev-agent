package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.ProjectId;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves a persistent, isolated project coordinate from Git remote configuration or workspace path.
 */
@ApplicationScoped
public class ProjectIdResolver {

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
        return ProjectId.fromCoordinate(resolveCoordinate(rootPath));
    }

    public String resolveCoordinate() {
        return resolveCoordinate(workspaceResolver.resolveRepoRoot());
    }

    public String resolveCoordinate(Path rootPath) {
        Objects.requireNonNull(rootPath, "rootPath must not be null");
        Optional<String> remote = probeGitRemote(rootPath);
        if (remote.isPresent()) {
            return normalizeRemote(remote.get());
        }
        return computeLocalFallback(rootPath);
    }

    public String normalizeRemote(String remoteUrl) {
        Objects.requireNonNull(remoteUrl, "remoteUrl must not be null");
        return GitRemoteUrlNormalizer.normalize(remoteUrl);
    }

    private Optional<String> probeGitRemote(Path rootPath) {
        ProcessResult result = subprocessExecutor.execute(
            List.of("git", "config", "--get", "remote.origin.url"),
            rootPath,
            Duration.ofSeconds(2)
        );
        if (!result.isSuccess()) {
            return Optional.empty();
        }
        String remote = result.stdOut().trim();
        if (remote.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(remote);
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
