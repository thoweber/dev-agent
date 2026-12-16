package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.DependencyCoordinate;
import guru.thomasweber.devagent.model.ErrorProneSpec;
import guru.thomasweber.devagent.spi.build.BackendBuildSystem;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.spi.framework.BackendFrameworkConvention;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Application service orchestrating backend build execution across dynamic build systems (Axis 1 SPI).
 * Coordinates repository discovery, command synthesis, subprocess lifecycle with timeouts,
 * and build output sanitization.
 */
@ApplicationScoped
public class BackendBuildService {

    public static final String DEFAULT_TARGET_DIR = TargetDir.DEFAULT_VALUE;
    public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(5);

    private static final String PROJECT_ROOT_REQUIRED = "projectRoot must not be null";

    private final WorkspaceContextResolver contextResolver;
    private final SubprocessExecutor subprocessExecutor;
    private final DevAgentConfigLoader configLoader;
    private final GitExcludeManager gitExcludeManager;

    @Inject
    public BackendBuildService(
        WorkspaceContextResolver contextResolver,
        SubprocessExecutor subprocessExecutor,
        DevAgentConfigLoader configLoader,
        GitExcludeManager gitExcludeManager
    ) {
        this.contextResolver = contextResolver;
        this.subprocessExecutor = subprocessExecutor;
        this.configLoader = configLoader;
        this.gitExcludeManager = gitExcludeManager;
    }

    public BackendBuildService(WorkspaceContextResolver contextResolver, SubprocessExecutor subprocessExecutor) {
        this(contextResolver, subprocessExecutor, new DevAgentConfigLoader(), new GitExcludeManager());
    }

    /**
     * Compiles the backend project in the active execution root.
     *
     * @param modulePath optional relative module path within a multi-module reactor
     * @return SanitizedLog containing exit code, clean stdout/stderr, and isolated error lines
     */
    public SanitizedLog compile(String modulePath) {
        return compile(resolveActiveRoot(), modulePath, resolveConfiguredTargetDir());
    }

    /**
     * Compiles the backend project with explicit project root and target build directory.
     *
     * @param projectRoot the repository or project root directory
     * @param modulePath optional relative module path within a multi-module reactor
     * @param targetDir target build output directory name (e.g. target-agent)
     * @return SanitizedLog containing exit code, clean stdout/stderr, and isolated error lines
     */
    public SanitizedLog compile(Path projectRoot, String modulePath, String targetDir) {
        Path effectiveRoot = Objects.requireNonNullElseGet(projectRoot, this::resolveActiveRoot);
        String effectiveTarget = TargetDir.of(targetDir).value();
        String safeModule = BackendBuildSystem.normalizeModulePath(effectiveRoot, modulePath).orElse("");
        ensureExcludes(effectiveRoot, effectiveTarget);

        BackendBuildSystem buildSystem = resolveBuildSystem(effectiveRoot);
        Optional<ErrorProneSpec> errorProneSpec = resolveErrorProneSpec(effectiveRoot);
        List<String> command;
        if (errorProneSpec.isPresent()) {
            command = buildSystem.buildCompileCommand(effectiveRoot, safeModule, effectiveTarget, errorProneSpec.get());
        } else {
            command = buildSystem.buildCompileCommand(effectiveRoot, safeModule, effectiveTarget);
        }

        return executeAndSanitize(buildSystem, command, effectiveRoot);
    }

    /**
     * Executes backend tests in the active execution root.
     *
     * @param testPattern class name pattern or method pattern (e.g. OrderServiceTest or *Test)
     * @param modulePath optional relative module path within a multi-module reactor
     * @return SanitizedLog containing exit code, clean stdout/stderr, and isolated error lines
     */
    public SanitizedLog test(String testPattern, String modulePath) {
        return test(resolveActiveRoot(), modulePath, testPattern, resolveConfiguredTargetDir());
    }

    /**
     * Executes backend tests with explicit project root and target build directory.
     *
     * @param projectRoot the repository or project root directory
     * @param modulePath optional relative module path within a multi-module reactor
     * @param testPattern class name pattern or method pattern (e.g. OrderServiceTest or *Test)
     * @param targetDir target build output directory name (e.g. target-agent)
     * @return SanitizedLog containing exit code, clean stdout/stderr, and isolated error lines
     */
    public SanitizedLog test(Path projectRoot, String modulePath, String testPattern, String targetDir) {
        Path effectiveRoot = Objects.requireNonNullElseGet(projectRoot, this::resolveActiveRoot);
        String effectiveTarget = TargetDir.of(targetDir).value();
        String safeModule = BackendBuildSystem.normalizeModulePath(effectiveRoot, modulePath).orElse("");
        String safePattern = BackendBuildSystem.normalizeTestPattern(testPattern).orElse("");
        ensureExcludes(effectiveRoot, effectiveTarget);

        BackendBuildSystem buildSystem = resolveBuildSystem(effectiveRoot);
        List<String> baseCommand = buildSystem.buildTestCommand(effectiveRoot, safeModule, safePattern, effectiveTarget);
        List<String> command = appendFrameworkTestFlags(effectiveRoot, baseCommand);

        return executeAndSanitize(buildSystem, command, effectiveRoot);
    }

    public List<DependencyCoordinate> extractChangedDependencies(Path projectRoot, String unifiedDiff) {
        Objects.requireNonNull(projectRoot, PROJECT_ROOT_REQUIRED);
        if (unifiedDiff.isBlank()) {
            return List.of();
        }
        Optional<BackendBuildSystem> buildSystem = resolveBuildSystemOptional(projectRoot);
        if (buildSystem.isPresent()) {
            return buildSystem.get().extractChangedDependencies(unifiedDiff, projectRoot);
        }
        return List.of();
    }

    public boolean hasApplicableBuildSystem(Path projectRoot) {
        Objects.requireNonNull(projectRoot, PROJECT_ROOT_REQUIRED);
        if (contextResolver.hasRegisteredBackendBuildSystems()) {
            return contextResolver.resolveBackendBuildSystem(projectRoot).isPresent();
        }
        return hasBackendBuildMarker(projectRoot);
    }

    public Optional<String> resolveSonarProjectKey(Path projectRoot) {
        Objects.requireNonNull(projectRoot, PROJECT_ROOT_REQUIRED);
        if (contextResolver.hasRegisteredBackendBuildSystems()) {
            return contextResolver.resolveBackendBuildSystem(projectRoot)
                .flatMap(buildSystem -> buildSystem.resolveSonarProjectKey(projectRoot));
        }
        if (hasApplicableBuildSystem(projectRoot)) {
            return resolveBuildSystemOptional(projectRoot)
                .flatMap(buildSystem -> buildSystem.resolveSonarProjectKey(projectRoot));
        }
        return Optional.empty();
    }

    public SanitizedLog sanitizeBuildLog(int exitCode, String rawStdout, String rawStderr) {
        String safeStdout = Objects.requireNonNullElse(rawStdout, "");
        String safeStderr = Objects.requireNonNullElse(rawStderr, "");
        return fallbackSanitize(exitCode, safeStdout, safeStderr);
    }

    public SanitizedLog sanitizeBuildLog(Path projectRoot, int exitCode, String rawStdout, String rawStderr) {
        String safeStdout = Objects.requireNonNullElse(rawStdout, "");
        String safeStderr = Objects.requireNonNullElse(rawStderr, "");
        Optional<BackendBuildSystem> buildSystem = resolveBuildSystemOptional(projectRoot);
        if (buildSystem.isPresent()) {
            return buildSystem.get().sanitizeOutput(exitCode, safeStdout, safeStderr);
        }
        return fallbackSanitize(exitCode, safeStdout, safeStderr);
    }

    private static SanitizedLog fallbackSanitize(int exitCode, String safeStdout, String safeStderr) {
        List<String> lines = new ArrayList<>();
        if (!safeStdout.isBlank()) {
            lines.addAll(safeStdout.lines().map(String::trim).filter(line -> !line.isEmpty()).toList());
        }
        return SanitizedLog.builder()
            .exitCode(exitCode)
            .cleanStdout(safeStdout)
            .cleanStderr(safeStderr)
            .errorCount(lines.size())
            .errorLines(Collections.unmodifiableList(lines))
            .build();
    }

    private Optional<BackendBuildSystem> resolveBuildSystemOptional(Path projectRoot) {
        Objects.requireNonNull(projectRoot, PROJECT_ROOT_REQUIRED);
        if (!contextResolver.hasRegisteredBackendBuildSystems()) {
            return Optional.empty();
        }
        return contextResolver.resolveBackendBuildSystem(projectRoot);
    }

    public static boolean hasBackendBuildMarker(Path projectRoot) {
        Objects.requireNonNull(projectRoot, PROJECT_ROOT_REQUIRED);
        return Files.isRegularFile(projectRoot.resolve("pom.xml"))
            || Files.isRegularFile(projectRoot.resolve("build.gradle"))
            || Files.isRegularFile(projectRoot.resolve("build.gradle.kts"));
    }

    private Path resolveActiveRoot() {
        return Objects.requireNonNullElseGet(contextResolver.resolveExecutionRoot(), contextResolver::resolveRepoRoot);
    }

    private String resolveConfiguredTargetDir() {
        return TargetDir.of(loadWorkspaceConfig().build().backend().targetDir()).value();
    }

    private DevAgentConfig loadWorkspaceConfig() {
        Path configFile = Objects.requireNonNullElse(
            contextResolver.resolveConfigFile(),
            Path.of("nonexistent-dev-agent-config.yaml")
        );
        if (!Files.isRegularFile(configFile)) {
            return configLoader.loadFromYaml("");
        }
        return configLoader.load(configFile);
    }

    private Optional<ErrorProneSpec> resolveErrorProneSpec(Path effectiveRoot) {
        Optional<BackendFrameworkConvention> convention = contextResolver.resolveBackendFrameworkConvention(effectiveRoot);
        if (convention.isEmpty()) {
            return Optional.empty();
        }
        DevAgentConfig.BuildConfig.BackendBuildConfig.ErrorProneConfig epConfig = loadWorkspaceConfig()
            .build()
            .backend()
            .errorProne();
        if (!epConfig.enabled()) {
            return Optional.empty();
        }
        return convention.get().getErrorProneSpec(epConfig.version());
    }

    private List<String> appendFrameworkTestFlags(Path effectiveRoot, List<String> baseCommand) {
        Optional<BackendFrameworkConvention> convention = contextResolver.resolveBackendFrameworkConvention(effectiveRoot);
        if (convention.isEmpty()) {
            return baseCommand;
        }
        if (loadWorkspaceConfig().build().backend().devServices().enabled()) {
            return baseCommand;
        }
        List<String> flags = Objects.requireNonNullElse(convention.get().getTestExecutionFlags(), List.of());
        if (flags.isEmpty()) {
            return baseCommand;
        }
        List<String> combined = new ArrayList<>(baseCommand);
        combined.addAll(flags);
        return Collections.unmodifiableList(combined);
    }

    private void ensureExcludes(Path effectiveRoot, String targetDir) {
        Path repoRoot = Objects.requireNonNullElse(contextResolver.resolveRepoRoot(), effectiveRoot);
        gitExcludeManager.ensureExcluded(repoRoot, targetDir);
    }

    private SanitizedLog executeAndSanitize(BackendBuildSystem buildSystem, List<String> command, Path workingDir) {
        ProcessResult result = subprocessExecutor.execute(command, workingDir, DEFAULT_TIMEOUT);
        SanitizedLog sanitized = buildSystem.sanitizeOutput(result.exitCode(), result.stdOut(), result.stdErr());

        if (result.timedOut() || result.truncated()) {
            List<String> errors = new ArrayList<>(sanitized.errorLines());
            if (result.timedOut()) {
                errors.add(0, "Build process timed out after " + DEFAULT_TIMEOUT.toMinutes() + " minutes");
            }
            if (result.truncated()) {
                errors.add("Build process output was truncated due to buffer limits");
            }
            int effectiveExitCode = sanitized.exitCode();
            if (result.timedOut() && effectiveExitCode == 0) {
                effectiveExitCode = 124;
            }
            return sanitized.toBuilder()
                .exitCode(effectiveExitCode)
                .errorCount(errors.size())
                .errorLines(Collections.unmodifiableList(errors))
                .build();
        }

        return sanitized;
    }

    private BackendBuildSystem resolveBuildSystem(Path projectRoot) {
        return contextResolver.resolveBackendBuildSystem(projectRoot)
            .orElseThrow(() -> new IllegalStateException("No applicable backend build system found for project root: " + projectRoot));
    }
}
