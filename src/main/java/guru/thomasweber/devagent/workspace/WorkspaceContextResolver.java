package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.TaskId;
import guru.thomasweber.devagent.spi.build.BackendBuildSystem;
import guru.thomasweber.devagent.spi.framework.BackendFrameworkConvention;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Auto-detects workspace boundaries, repository root, build systems, and frontend subsystems.
 * Serves as the single authoritative component for workspace path resolution.
 */
@ApplicationScoped
public class WorkspaceContextResolver {

    private static final String USER_DIR = "user.dir";

    private final Path workingDir;
    private final Supplier<List<BackendBuildSystem>> backendBuildSystemsSupplier;
    private final Supplier<List<BackendFrameworkConvention>> backendFrameworkConventionsSupplier;

    @Inject
    public WorkspaceContextResolver(
        Instance<BackendBuildSystem> backendBuildSystems,
        Instance<BackendFrameworkConvention> backendFrameworkConventions
    ) {
        this(
            Path.of(System.getProperty(USER_DIR)),
            toSupplier(backendBuildSystems),
            toSupplier(backendFrameworkConventions)
        );
    }

    public WorkspaceContextResolver(Instance<BackendBuildSystem> backendBuildSystems) {
        this(Path.of(System.getProperty(USER_DIR)), toSupplier(backendBuildSystems), List::of);
    }

    public WorkspaceContextResolver(
        Path workingDir,
        Instance<BackendBuildSystem> backendBuildSystems,
        Instance<BackendFrameworkConvention> backendFrameworkConventions
    ) {
        this(workingDir, toSupplier(backendBuildSystems), toSupplier(backendFrameworkConventions));
    }

    public WorkspaceContextResolver(Path workingDir, Instance<BackendBuildSystem> backendBuildSystems) {
        this(workingDir, toSupplier(backendBuildSystems), List::of);
    }

    public WorkspaceContextResolver(Path workingDir) {
        this(workingDir, List::of, List::of);
    }

    public WorkspaceContextResolver() {
        this(Path.of(System.getProperty(USER_DIR)), List::of, List::of);
    }

    private WorkspaceContextResolver(
        Path workingDir,
        Supplier<List<BackendBuildSystem>> backendBuildSystemsSupplier,
        Supplier<List<BackendFrameworkConvention>> backendFrameworkConventionsSupplier
    ) {
        this.workingDir = Objects.requireNonNull(workingDir, "workingDir must not be null");
        this.backendBuildSystemsSupplier = Objects.requireNonNull(backendBuildSystemsSupplier, "backendBuildSystemsSupplier must not be null");
        this.backendFrameworkConventionsSupplier = Objects.requireNonNull(backendFrameworkConventionsSupplier, "backendFrameworkConventionsSupplier must not be null");
    }

    private static <T> Supplier<List<T>> toSupplier(Instance<T> instance) {
        if (isNull(instance)) {
            return List::of;
        }
        return () -> {
            if (instance.isUnsatisfied()) {
                return List.of();
            }
            return instance.stream().toList();
        };
    }

    /**
     * Resolves the effective workspace root from CLI arguments and optional parent command option.
     *
     * @param cliDir direct command option string
     * @param parentDir inherited parent command option string
     * @return canonical Path to the effective workspace root
     */
    public static Path resolveEffectiveRoot(String cliDir, String parentDir) {
        if (nonNull(cliDir) && !cliDir.equals(".") && !cliDir.isBlank()) {
            return Paths.get(cliDir).toAbsolutePath().normalize();
        }
        if (nonNull(parentDir) && !parentDir.equals(".") && !parentDir.isBlank()) {
            return Paths.get(parentDir).toAbsolutePath().normalize();
        }
        return Path.of(System.getProperty(USER_DIR)).toAbsolutePath().normalize();
    }

    /**
     * Finds the repository root by traversing parent directories up to root.
     * Looks for .git, pom.xml, or build.gradle.
     *
     * @return Path to repository root, or fallback to workingDir if not found
     */
    public Path resolveRepoRoot() {
        Path current = workingDir.toAbsolutePath().normalize();
        Path highestBuildRoot = null;
        Path gitDirRoot = null;
        Path gitFileRoot = null;

        while (nonNull(current)) {
            Path dotGit = current.resolve(".git");
            if (isNull(gitDirRoot) && Files.isDirectory(dotGit)) {
                gitDirRoot = current;
            } else if (isNull(gitFileRoot) && Files.exists(dotGit)) {
                gitFileRoot = current;
            }
            if (Files.exists(current.resolve("pom.xml")) ||
                Files.exists(current.resolve("build.gradle")) ||
                Files.exists(current.resolve("build.gradle.kts"))) {
                highestBuildRoot = current;
            }
            current = current.getParent();
        }

        if (nonNull(gitDirRoot)) {
            return gitDirRoot;
        }
        if (nonNull(gitFileRoot)) {
            return gitFileRoot;
        }
        if (nonNull(highestBuildRoot)) {
            return highestBuildRoot;
        }
        return workingDir.toAbsolutePath().normalize();
    }

    /**
     * Resolves the active execution root, preferring a bound isolated worktree over the primary repository root.
     */
    public Path resolveExecutionRoot() {
        return WorktreeExecutionContext.currentWorktreeRoot().orElseGet(this::resolveRepoRoot);
    }

    /**
     * Scans for frontend subsystem directories.
     *
     * @return Optional containing frontend root Path if detected
     */
    public Optional<Path> resolveFrontendRoot() {
        Path root = resolveRepoRoot();
        for (String candidate : new String[]{"frontend", "ui", "src/main/webapp", "webapp"}) {
            Path candidatePath = root.resolve(candidate);
            if (Files.isDirectory(candidatePath) &&
                (Files.exists(candidatePath.resolve("package.json")) || Files.exists(candidatePath.resolve("angular.json")))) {
                return Optional.of(candidatePath);
            }
        }
        return Optional.empty();
    }

    /**
     * Resolves the applicable backend build system with the highest priority for the given project root.
     *
     * @param projectRoot the repository or project root path
     * @return Optional containing the matching BackendBuildSystem, or empty if none applicable
     */
    public boolean hasRegisteredBackendBuildSystems() {
        return !backendBuildSystemsSupplier.get().isEmpty();
    }

    public Optional<BackendBuildSystem> resolveBackendBuildSystem(Path projectRoot) {
        if (isNull(projectRoot)) {
            return Optional.empty();
        }
        return backendBuildSystemsSupplier.get().stream()
            .filter(bs -> bs.isApplicable(projectRoot))
            .max(Comparator.comparingInt(BackendBuildSystem::priority));
    }

    /**
     * Resolves the applicable backend build system with the highest priority for this workspace repository root.
     *
     * @return Optional containing the matching BackendBuildSystem, or empty if none applicable
     */
    public Optional<BackendBuildSystem> resolveBackendBuildSystem() {
        return resolveBackendBuildSystem(resolveRepoRoot());
    }

    public boolean hasRegisteredBackendFrameworkConventions() {
        return !backendFrameworkConventionsSupplier.get().isEmpty();
    }

    public Optional<BackendFrameworkConvention> resolveBackendFrameworkConvention(Path projectRoot) {
        if (isNull(projectRoot)) {
            return Optional.empty();
        }
        return backendFrameworkConventionsSupplier.get().stream()
            .filter(convention -> convention.isApplicable(projectRoot))
            .max(Comparator.comparingInt(BackendFrameworkConvention::priority));
    }

    public Optional<BackendFrameworkConvention> resolveBackendFrameworkConvention() {
        return resolveBackendFrameworkConvention(resolveExecutionRoot());
    }

    /**
     * Resolves the target directory for sliced agent builds.
     */
    public Path resolveAgentTargetDir() {
        return resolveExecutionRoot().resolve(TargetDir.DEFAULT_VALUE);
    }

    /**
     * Resolves the cache directory for sliced agent build and test caches.
     */
    public Path resolveAgentCacheDir() {
        return resolveExecutionRoot().resolve(".cache-agent");
    }

    /**
     * Resolves the root directory containing dedicated task worktrees.
     */
    public Path resolveWorktreesRoot() {
        return WorktreeLayout.forRoot(resolveRepoRoot()).worktreesRoot();
    }

    /**
     * Resolves the dedicated worktree directory for a specific task.
     */
    public Path resolveWorktreeDir(String taskId) {
        return WorktreeLayout.forRoot(resolveRepoRoot()).worktreeDir(TaskId.of(taskId));
    }

    /**
     * Resolves the .agents metadata directory.
     */
    public Path resolveAgentsDir() {
        return resolveRepoRoot().resolve(".agents");
    }

    /**
     * Resolves the .agents/rules directory.
     */
    public Path resolveRulesDir() {
        return resolveAgentsDir().resolve("rules");
    }

    /**
     * Resolves the .agents/dev-agent.yaml declarative config path.
     */
    public Path resolveConfigFile() {
        return resolveAgentsDir().resolve("dev-agent.yaml");
    }

    /**
     * Creates a jail validator anchored to the active execution root.
     */
    public WorkspaceJailValidator getJailValidator() {
        return new WorkspaceJailValidator(resolveExecutionRoot());
    }

    public Path getWorkingDir() {
        return workingDir;
    }

    public Path getProjectRoot() {
        return resolveRepoRoot();
    }
}
