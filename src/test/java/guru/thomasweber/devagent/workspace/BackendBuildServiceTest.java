package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.DependencyCoordinate;
import guru.thomasweber.devagent.model.ErrorProneSpec;
import guru.thomasweber.devagent.spi.build.BackendBuildSystem;
import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.spi.framework.BackendFrameworkConvention;
import guru.thomasweber.devagent.testutil.ProcessResultMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BackendBuildServiceTest {

    @TempDir
    Path repoRoot;

    @Test
    @DisplayName("Given applicable build system - when compile called - then executes compile command and returns sanitized log")
    void givenApplicableBuildSystem_whenCompileCalled_thenExecutesCompileCommandAndReturnsSanitizedLog() {
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);

        when(contextResolver.resolveRepoRoot()).thenReturn(repoRoot);
        when(contextResolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(buildSystem));

        List<String> command = List.of("./mvnw", "-B", "-Dproject.build.directory=target-agent", "-pl", "core", "-am", "test-compile");
        when(buildSystem.buildCompileCommand(repoRoot, "core", "target-agent")).thenReturn(command);

        ProcessResult processResult = ProcessResultMother.success("[INFO] BUILD SUCCESS");
        when(subprocessExecutor.execute(eq(command), eq(repoRoot), any(Duration.class))).thenReturn(processResult);

        SanitizedLog expectedLog = SanitizedLog.builder()
            .exitCode(0)
            .errorCount(0)
            .cleanStdout("[INFO] BUILD SUCCESS")
            .build();
        when(buildSystem.sanitizeOutput(0, "[INFO] BUILD SUCCESS", "")).thenReturn(expectedLog);

        BackendBuildService service = new BackendBuildService(contextResolver, subprocessExecutor);
        SanitizedLog actualLog = service.compile("core");

        assertThat(actualLog).isEqualTo(expectedLog);
        verify(buildSystem).buildCompileCommand(repoRoot, "core", "target-agent");
        verify(subprocessExecutor).execute(eq(command), eq(repoRoot), any(Duration.class));
    }

    @Test
    @DisplayName("Given applicable build system - when test called - then executes test command with testPattern and returns sanitized log")
    void givenApplicableBuildSystem_whenTestCalled_thenExecutesTestCommandWithTestPatternAndReturnsSanitizedLog() {
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);

        when(contextResolver.resolveRepoRoot()).thenReturn(repoRoot);
        when(contextResolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(buildSystem));

        List<String> command = List.of("./mvnw", "-B", "-Dproject.build.directory=target-agent", "test", "-Dtest=OrderServiceTest");
        when(buildSystem.buildTestCommand(repoRoot, "", "OrderServiceTest", "target-agent")).thenReturn(command);

        ProcessResult processResult = ProcessResultMother.failure(1, "[ERROR] Tests run: 1, Failures: 1", "");
        when(subprocessExecutor.execute(eq(command), eq(repoRoot), any(Duration.class))).thenReturn(processResult);

        SanitizedLog expectedLog = SanitizedLog.builder()
            .exitCode(1)
            .errorCount(1)
            .errorLines(List.of("AssertionFailedError"))
            .build();
        when(buildSystem.sanitizeOutput(1, "[ERROR] Tests run: 1, Failures: 1", "")).thenReturn(expectedLog);

        BackendBuildService service = new BackendBuildService(contextResolver, subprocessExecutor);
        SanitizedLog actualLog = service.test("OrderServiceTest", null);

        assertThat(actualLog).isEqualTo(expectedLog);
        assertThat(actualLog.hasErrors()).isTrue();
    }

    @Test
    @DisplayName("Given no applicable build system - when compile called - then throws IllegalStateException")
    void givenNoApplicableBuildSystem_whenCompileCalled_thenThrowsIllegalStateException() {
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);

        when(contextResolver.resolveRepoRoot()).thenReturn(repoRoot);
        when(contextResolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.empty());

        BackendBuildService service = new BackendBuildService(contextResolver, subprocessExecutor);

        assertThatThrownBy(() -> service.compile("core"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("No applicable backend build system");
    }

    @Test
    @DisplayName("Given custom projectRoot and targetDir - when compile called - then uses explicit parameters")
    void givenCustomProjectRootAndTargetDir_whenCompileCalled_thenUsesExplicitParameters(@TempDir Path customRoot) {
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);

        when(contextResolver.resolveBackendBuildSystem(customRoot)).thenReturn(Optional.of(buildSystem));

        List<String> command = List.of("./mvnw", "-B", "-Dproject.build.directory=custom-target", "test-compile");
        when(buildSystem.buildCompileCommand(customRoot, "", "custom-target")).thenReturn(command);

        ProcessResult processResult = ProcessResultMother.success("OK");
        when(subprocessExecutor.execute(eq(command), eq(customRoot), any(Duration.class))).thenReturn(processResult);

        SanitizedLog expectedLog = SanitizedLog.builder().exitCode(0).build();
        when(buildSystem.sanitizeOutput(0, "OK", "")).thenReturn(expectedLog);

        BackendBuildService service = new BackendBuildService(contextResolver, subprocessExecutor);
        SanitizedLog actualLog = service.compile(customRoot, "", "custom-target");

        assertThat(actualLog).isEqualTo(expectedLog);
    }

    @Test
    @DisplayName("Given custom projectRoot and targetDir - when test called - then uses explicit parameters")
    void givenCustomProjectRootAndTargetDir_whenTestCalled_thenUsesExplicitParameters(@TempDir Path customRoot) {
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);

        when(contextResolver.resolveBackendBuildSystem(customRoot)).thenReturn(Optional.of(buildSystem));

        List<String> command = List.of("./mvnw", "-B", "-Dproject.build.directory=custom-target", "test", "-Dtest=*Test");
        when(buildSystem.buildTestCommand(customRoot, "app", "*Test", "custom-target")).thenReturn(command);

        ProcessResult processResult = ProcessResultMother.success("OK");
        when(subprocessExecutor.execute(eq(command), eq(customRoot), any(Duration.class))).thenReturn(processResult);

        SanitizedLog expectedLog = SanitizedLog.builder().exitCode(0).build();
        when(buildSystem.sanitizeOutput(0, "OK", "")).thenReturn(expectedLog);

        BackendBuildService service = new BackendBuildService(contextResolver, subprocessExecutor);
        SanitizedLog actualLog = service.test(customRoot, "app", "*Test", "custom-target");

        assertThat(actualLog).isEqualTo(expectedLog);
    }

    @Test
    @DisplayName("Given null or blank parameters in explicit overloads - when called - then falls back to defaults")
    void givenNullOrBlankParametersInExplicitOverloads_whenCalled_thenFallsBackToDefaults() {
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);

        when(contextResolver.resolveRepoRoot()).thenReturn(repoRoot);
        when(contextResolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(buildSystem));

        ProcessResult processResult = ProcessResultMother.success("");
        when(subprocessExecutor.execute(any(), eq(repoRoot), any(Duration.class))).thenReturn(processResult);
        SanitizedLog expectedLog = SanitizedLog.builder().exitCode(0).build();
        when(buildSystem.sanitizeOutput(eq(0), any(), any())).thenReturn(expectedLog);

        BackendBuildService service = new BackendBuildService(contextResolver, subprocessExecutor);

        // Test compile with null root, null target, blank target
        service.compile(null, "mod", null);
        service.compile(null, "mod", "   ");

        // Test test with null root, null target, blank target
        service.test(null, "mod", "*Test", null);
        service.test(null, "mod", "*Test", "   ");

        verify(buildSystem, atLeast(2)).buildCompileCommand(repoRoot, "mod", "target-agent");
        verify(buildSystem, atLeast(2)).buildTestCommand(repoRoot, "mod", "*Test", "target-agent");
    }

    @Test
    @DisplayName("Given subprocess timeout - when executed - then injects timeout notice and exit code 124")
    void givenSubprocessTimeout_whenExecuted_thenInjectsTimeoutNoticeAndExitCode124() {
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);

        when(contextResolver.resolveRepoRoot()).thenReturn(repoRoot);
        when(contextResolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(buildSystem));

        List<String> command = List.of("./mvnw", "test-compile");
        when(buildSystem.buildCompileCommand(repoRoot, "", "target-agent")).thenReturn(command);

        ProcessResult timedOutResult = ProcessResultMother.timedOut();
        when(subprocessExecutor.execute(eq(command), eq(repoRoot), any(Duration.class))).thenReturn(timedOutResult);

        SanitizedLog baseLog = SanitizedLog.builder().exitCode(0).build();
        when(buildSystem.sanitizeOutput(124, "", "Process timed out")).thenReturn(baseLog);

        BackendBuildService service = new BackendBuildService(contextResolver, subprocessExecutor);
        SanitizedLog actualLog = service.compile((String) null);

        assertThat(actualLog.exitCode()).isEqualTo(124);
        assertThat(actualLog.errorLines()).contains("Build process timed out after 5 minutes");
        assertThat(actualLog.hasErrors()).isTrue();
    }

    @Test
    @DisplayName("Given truncated subprocess output - when executed - then appends truncation notice to error lines")
    void givenTruncatedSubprocessOutput_whenExecuted_thenAppendsTruncationNotice() {
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);

        when(contextResolver.resolveRepoRoot()).thenReturn(repoRoot);
        when(contextResolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(buildSystem));

        List<String> command = List.of("./mvnw", "test");
        when(buildSystem.buildTestCommand(repoRoot, "", "", "target-agent")).thenReturn(command);

        ProcessResult truncatedResult = ProcessResultMother.truncated("huge output");
        when(subprocessExecutor.execute(eq(command), eq(repoRoot), any(Duration.class))).thenReturn(truncatedResult);

        SanitizedLog baseLog = SanitizedLog.builder().exitCode(0).build();
        when(buildSystem.sanitizeOutput(0, "huge output", "")).thenReturn(baseLog);

        BackendBuildService service = new BackendBuildService(contextResolver, subprocessExecutor);
        SanitizedLog actualLog = service.test(null, null);

        assertThat(actualLog.errorLines()).contains("Build process output was truncated due to buffer limits");
    }

    @Test
    @DisplayName("Given WorktreeExecutionContext and custom dev-agent.yaml target-dir - when compile called - then executes in worktree with configured target-dir and git excludes")
    void givenWorktreeContextAndCustomTargetDir_whenCompileCalled_thenSlicesTargetAndUpdatesExcludes() throws Exception {
        Files.createDirectories(repoRoot.resolve(".git/info"));
        Files.createDirectories(repoRoot.resolve(".agents"));
        Files.writeString(repoRoot.resolve(".agents/dev-agent.yaml"), """
            agent:
              build:
                backend:
                  target-dir: "target-custom"
            """);
        Path worktreeRoot = Files.createDirectories(repoRoot.resolve(".git/dev-agent-worktrees/TASK-430"));

        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);

        when(contextResolver.resolveRepoRoot()).thenReturn(repoRoot);
        when(contextResolver.resolveExecutionRoot()).thenReturn(worktreeRoot);
        when(contextResolver.resolveConfigFile()).thenReturn(repoRoot.resolve(".agents/dev-agent.yaml"));
        when(contextResolver.resolveBackendBuildSystem(worktreeRoot)).thenReturn(Optional.of(buildSystem));

        List<String> command = List.of("./mvnw", "-B", "-Dproject.build.directory=target-custom", "test-compile");
        when(buildSystem.buildCompileCommand(worktreeRoot, "", "target-custom")).thenReturn(command);
        when(subprocessExecutor.execute(eq(command), eq(worktreeRoot), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("OK"));
        SanitizedLog expected = SanitizedLog.builder().exitCode(0).build();
        when(buildSystem.sanitizeOutput(0, "OK", "")).thenReturn(expected);

        BackendBuildService service = new BackendBuildService(
            contextResolver,
            subprocessExecutor,
            new DevAgentConfigLoader(),
            new GitExcludeManager()
        );

        SanitizedLog result = WorktreeExecutionContext.runInWorktree(worktreeRoot, () -> service.compile(null));

        assertThat(result).isEqualTo(expected);
        assertThat(Files.readAllLines(repoRoot.resolve(".git/info/exclude"))).contains("target-custom/", ".cache-agent/");
    }

    @Test
    @DisplayName("Given various build markers - when hasBackendBuildMarker called - then detects pom, gradle, kts, or null cleanly")
    void givenBuildMarkers_whenHasBackendBuildMarker_thenDetectsCleanly() throws Exception {
        assertThatThrownBy(() -> BackendBuildService.hasBackendBuildMarker(null))
            .isInstanceOf(NullPointerException.class);
        assertThat(BackendBuildService.hasBackendBuildMarker(repoRoot)).isFalse();

        Files.writeString(repoRoot.resolve("build.gradle.kts"), "");
        assertThat(BackendBuildService.hasBackendBuildMarker(repoRoot)).isTrue();
    }

    @Test
    @DisplayName("Given registered Axis 1 SPI build system without Maven/Gradle markers - hasApplicableBuildSystem queries SPI cleanly")
    void givenCustomSpiBuildSystem_whenHasApplicableBuildSystem_thenQueriesSpi() throws Exception {
        WorkspaceContextResolver customResolver = mock(WorkspaceContextResolver.class);
        BackendBuildSystem customBuild = mock(BackendBuildSystem.class);
        Path otherDir = repoRoot.resolve("empty-project");
        Files.createDirectories(otherDir);

        when(customResolver.hasRegisteredBackendBuildSystems()).thenReturn(true);
        when(customResolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(customBuild));
        when(customResolver.resolveBackendBuildSystem(otherDir)).thenReturn(Optional.empty());

        BackendBuildService service = new BackendBuildService(
            customResolver,
            mock(SubprocessExecutor.class),
            new DevAgentConfigLoader(),
            new GitExcludeManager()
        );
        assertThat(service.hasApplicableBuildSystem(repoRoot)).isTrue();
        assertThat(service.hasApplicableBuildSystem(otherDir)).isFalse();
        assertThatThrownBy(() -> service.hasApplicableBuildSystem(null))
            .isInstanceOf(NullPointerException.class);

        BackendBuildService fallbackService = new BackendBuildService(
            new WorkspaceContextResolver(otherDir),
            mock(SubprocessExecutor.class)
        );
        assertThat(fallbackService.hasApplicableBuildSystem(otherDir)).isFalse();
        Files.writeString(otherDir.resolve("pom.xml"), "<project/>");
        assertThat(fallbackService.hasApplicableBuildSystem(otherDir)).isTrue();
    }

    @Test
    @DisplayName("Given BackendBuildService SPI delegation - when resolveSonarProjectKey and sanitizeBuildLog called - then delegates or falls back cleanly")
    void givenSpiDelegation_whenResolvingSonarKeyOrSanitizingLog_thenDelegatesCleanly() {
        WorkspaceContextResolver resolver = mock(WorkspaceContextResolver.class);
        BackendBuildSystem customBuild = mock(BackendBuildSystem.class);
        when(resolver.hasRegisteredBackendBuildSystems()).thenReturn(true);
        when(resolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(customBuild));
        when(customBuild.resolveSonarProjectKey(repoRoot)).thenReturn(Optional.of("custom_sonar_key"));
        SanitizedLog spiLog = SanitizedLog.builder().exitCode(1).errorCount(1).errorLines(List.of("SPI error")).build();
        when(customBuild.sanitizeOutput(1, "raw out", "raw err")).thenReturn(spiLog);

        BackendBuildService service = new BackendBuildService(
            resolver, mock(SubprocessExecutor.class), new DevAgentConfigLoader(), new GitExcludeManager()
        );

        assertThatThrownBy(() -> service.resolveSonarProjectKey(null))
            .isInstanceOf(NullPointerException.class);
        assertThat(service.resolveSonarProjectKey(repoRoot)).contains("custom_sonar_key");
        assertThat(service.sanitizeBuildLog(repoRoot, 1, "raw out", "raw err")).isEqualTo(spiLog);

        when(resolver.hasRegisteredBackendBuildSystems()).thenReturn(false);
        assertThat(service.resolveSonarProjectKey(repoRoot)).isEmpty();
        SanitizedLog plainLog = service.sanitizeBuildLog(1, "line 1\n\nline 2", "err");
        assertThat(plainLog.errorLines()).containsExactly("line 1", "line 2");
    }

    @Test
    @DisplayName("Given active BackendFrameworkConvention - when compile and test called - then passes ErrorProneSpec and framework test flags")
    void givenFrameworkConvention_whenCompileAndTestCalled_thenPassesErrorProneAndTestFlags() {
        WorkspaceContextResolver resolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);
        BackendFrameworkConvention convention = mock(BackendFrameworkConvention.class);

        ErrorProneSpec epSpec = ErrorProneSpec.builder()
            .enabled(true)
            .groupId("com.google.errorprone")
            .artifactId("error_prone_core")
            .version("2.51.0")
            .compilerArgs(List.of("-Xplugin:ErrorProne"))
            .build();
        when(resolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(buildSystem));
        when(resolver.resolveBackendFrameworkConvention(repoRoot)).thenReturn(Optional.of(convention));
        when(convention.getErrorProneSpec("2.51.0")).thenReturn(Optional.of(epSpec));
        when(convention.getTestExecutionFlags()).thenReturn(List.of("-Dquarkus.devservices.enabled=false"));

        List<String> compileCmd = List.of("./mvnw", "-B", "-f", "target-agent/errorprone-pom.xml", "test-compile");
        when(buildSystem.buildCompileCommand(repoRoot, "", "target-agent", epSpec)).thenReturn(compileCmd);
        when(buildSystem.buildTestCommand(repoRoot, "", "*Test", "target-agent"))
            .thenReturn(List.of("./mvnw", "-B", "-Dproject.build.directory=target-agent", "test", "-Dtest=*Test"));
        when(subprocessExecutor.execute(any(), eq(repoRoot), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("OK"));
        when(buildSystem.sanitizeOutput(0, "OK", "")).thenReturn(SanitizedLog.builder().exitCode(0).build());

        BackendBuildService service = new BackendBuildService(
            resolver, subprocessExecutor, new DevAgentConfigLoader(), new GitExcludeManager()
        );
        service.compile(repoRoot, "", "target-agent");
        service.test(repoRoot, "", "*Test", "target-agent");

        verify(buildSystem).buildCompileCommand(repoRoot, "", "target-agent", epSpec);
        verify(subprocessExecutor).execute(
            eq(List.of("./mvnw", "-B", "-Dproject.build.directory=target-agent", "test", "-Dtest=*Test", "-Dquarkus.devservices.enabled=false")),
            eq(repoRoot),
            any(Duration.class)
        );
    }

    @Test
    @DisplayName("Given disabled ErrorProne, enabled DevServices, empty flags, and extractChangedDependencies - when invoked - then honors config and fallbacks")
    void givenDisabledFlagsAndDependencyExtraction_whenInvoked_thenHonorsFallbacks() throws Exception {
        Files.createDirectories(repoRoot.resolve(".agents"));
        Files.writeString(repoRoot.resolve(".agents/dev-agent.yaml"), """
            agent:
              build:
                backend:
                  dev-services:
                    enabled: true
                  error-prone:
                    enabled: false
            """);
        Files.writeString(repoRoot.resolve("pom.xml"), "<project/>");

        WorkspaceContextResolver resolver = mock(WorkspaceContextResolver.class);
        SubprocessExecutor subprocessExecutor = mock(SubprocessExecutor.class);
        BackendBuildSystem buildSystem = mock(BackendBuildSystem.class);
        BackendFrameworkConvention convention = mock(BackendFrameworkConvention.class);

        when(resolver.resolveRepoRoot()).thenReturn(repoRoot);
        when(resolver.resolveConfigFile()).thenReturn(repoRoot.resolve(".agents/dev-agent.yaml"));
        when(resolver.hasRegisteredBackendBuildSystems()).thenReturn(true);
        when(resolver.resolveBackendBuildSystem(repoRoot)).thenReturn(Optional.of(buildSystem));
        when(resolver.resolveBackendFrameworkConvention(repoRoot)).thenReturn(Optional.of(convention));
        List<DependencyCoordinate> expectedDeps = List.of(new DependencyCoordinate("Maven", "g:a", "1.0.0"));
        when(buildSystem.extractChangedDependencies("+diff", repoRoot)).thenReturn(expectedDeps);
        when(buildSystem.buildCompileCommand(repoRoot, "", "target-agent")).thenReturn(List.of("mvn", "test-compile"));
        when(buildSystem.buildTestCommand(repoRoot, "", "*Test", "target-agent")).thenReturn(List.of("mvn", "test"));
        when(subprocessExecutor.execute(any(), eq(repoRoot), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("OK"));
        when(buildSystem.sanitizeOutput(0, "OK", "")).thenReturn(SanitizedLog.builder().exitCode(0).build());

        BackendBuildService service = new BackendBuildService(
            resolver, subprocessExecutor, new DevAgentConfigLoader(), new GitExcludeManager()
        );
        assertThat(service.extractChangedDependencies(repoRoot, "+diff")).isEqualTo(expectedDeps);
        service.compile(repoRoot, "", "target-agent");
        service.test(repoRoot, "", "*Test", "target-agent");

        // Disabled dev-services with empty convention flags + unregistered build system fallbacks
        Files.writeString(repoRoot.resolve(".agents/dev-agent.yaml"), "");
        when(convention.getTestExecutionFlags()).thenReturn(List.of());
        service.test(repoRoot, "", "*Test", "target-agent");

        when(resolver.hasRegisteredBackendBuildSystems()).thenReturn(false);
        assertThat(service.extractChangedDependencies(repoRoot, "+diff")).isEmpty();
        assertThat(service.resolveSonarProjectKey(repoRoot)).isEmpty();
        assertThat(service.sanitizeBuildLog(repoRoot, 0, "  ", "")).satisfies(log -> assertThat(log.errorLines()).isEmpty());
    }
}
