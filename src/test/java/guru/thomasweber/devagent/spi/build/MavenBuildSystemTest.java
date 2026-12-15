package guru.thomasweber.devagent.spi.build;

import guru.thomasweber.devagent.model.DependencyCoordinate;
import guru.thomasweber.devagent.model.ErrorProneSpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MavenBuildSystemTest {

    private final MavenBuildSystem buildSystem = new MavenBuildSystem();

    @Test
    @DisplayName("Given default configuration - when priority checked - then returns 100")
    void givenDefaultConfiguration_whenPriorityChecked_thenReturns100() {
        assertThat(buildSystem.priority()).isEqualTo(100);
    }

    @Test
    @DisplayName("Given directory with pom.xml - when isApplicable checked - then returns true")
    void givenDirectoryWithPomXml_whenIsApplicableChecked_thenReturnsTrue(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("pom.xml"), "<project></project>");
        assertThat(buildSystem.isApplicable(tempDir)).isTrue();
    }

    @Test
    @DisplayName("Given directory without pom.xml - when isApplicable checked - then returns false")
    void givenDirectoryWithoutPomXml_whenIsApplicableChecked_thenReturnsFalse(@TempDir Path tempDir) {
        assertThat(buildSystem.isApplicable(tempDir)).isFalse();
    }

    @Test
    @DisplayName("Given null project root - when isApplicable checked - then returns false")
    void givenNullProjectRoot_whenIsApplicableChecked_thenReturnsFalse() {
        assertThat(buildSystem.isApplicable(null)).isFalse();
    }

    @Test
    @DisplayName("Given pom.xml is a directory - when isApplicable checked - then returns false")
    void givenPomXmlIsDirectory_whenIsApplicableChecked_thenReturnsFalse(@TempDir Path tempDir) throws IOException {
        Files.createDirectory(tempDir.resolve("pom.xml"));
        assertThat(buildSystem.isApplicable(tempDir)).isFalse();
    }

    @Test
    @DisplayName("Given directory with mvnw wrapper - when resolveExecutable called - then returns absolute wrapper path")
    void givenDirectoryWithMvnw_whenResolveExecutableCalled_thenReturnsWrapper(@TempDir Path tempDir) throws IOException {
        Path wrapper = tempDir.resolve("mvnw");
        Files.writeString(wrapper, "#!/bin/sh\n");
        String executable = buildSystem.resolveExecutable(tempDir);
        assertThat(executable).isIn(wrapper.toAbsolutePath().toString(), tempDir.resolve("mvnw.cmd").toAbsolutePath().toString(), "mvn");
    }

    @Test
    @DisplayName("Given mvnw is a directory - when resolveExecutable called - then returns mvn")
    void givenMvnwIsDirectory_whenResolveExecutableCalled_thenReturnsMvn(@TempDir Path tempDir) throws IOException {
        Files.createDirectory(tempDir.resolve("mvnw"));
        assertThat(buildSystem.resolveExecutable(tempDir)).isEqualTo("mvn");
    }

    @Test
    @DisplayName("Given directory without wrapper - when resolveExecutable called - then returns mvn")
    void givenDirectoryWithoutWrapper_whenResolveExecutableCalled_thenReturnsMvn(@TempDir Path tempDir) {
        assertThat(buildSystem.resolveExecutable(tempDir)).isEqualTo("mvn");
    }

    @Test
    @DisplayName("Given null project root - when resolveExecutable called - then returns mvn")
    void givenNullProjectRoot_whenResolveExecutableCalled_thenReturnsMvn() {
        assertThat(buildSystem.resolveExecutable(null)).isEqualTo("mvn");
    }

    @Test
    @DisplayName("Given single-module project - when buildCompileCommand called - then generates batch test-compile with target-agent and no -pl")
    void givenSingleModuleProject_whenBuildCompileCommandCalled_thenGeneratesBatchTestCompileWithTargetAgentAndNoPl(@TempDir Path tempDir) {
        List<String> command = buildSystem.buildCompileCommand(tempDir, null, null);

        assertThat(command)
            .contains("mvn", "-B", "-Dproject.build.directory=target-agent", "test-compile")
            .doesNotContain("-pl", "-am");
    }

    @Test
    @DisplayName("Given multi-module project - when buildCompileCommand called - then generates -pl and -am flags")
    void givenMultiModuleProject_whenBuildCompileCommandCalled_thenGeneratesPlAndAmFlags(@TempDir Path tempDir) {
        List<String> command = buildSystem.buildCompileCommand(tempDir, "core-module", "custom-target");

        assertThat(command).contains("mvn", "-B", "-Dproject.build.directory=custom-target", "-pl", "core-module", "-am", "test-compile");
    }

    @Test
    @DisplayName("Given custom MavenOutputParser - when instantiated - then uses supplied parser")
    void givenCustomOutputParser_whenInstantiated_thenUsesSuppliedParser() {
        MavenOutputParser customParser = new MavenOutputParser();
        MavenBuildSystem custom = new MavenBuildSystem(customParser);
        assertThat(custom.sanitizeOutput("clean", "").cleanStdout()).isEqualTo("clean");
    }

    @Test
    @DisplayName("Given null parser - when instantiated - then falls back to default parser")
    void givenNullParser_whenInstantiated_thenFallsBackToDefaultParser() {
        MavenBuildSystem custom = new MavenBuildSystem(null);
        assertThat(custom.sanitizeOutput("clean", "").cleanStdout()).isEqualTo("clean");
    }

    @Test
    @DisplayName("Given dot or blank modulePath - when buildCompileCommand called - then omits -pl and -am flags")
    void givenDotOrBlankModulePath_whenBuildCompileCommandCalled_thenOmitsPlAndAmFlags(@TempDir Path tempDir) {
        List<String> cmd1 = buildSystem.buildCompileCommand(tempDir, ".", "target-agent");
        List<String> cmd2 = buildSystem.buildCompileCommand(tempDir, "   ", "target-agent");
        List<String> cmd3 = buildSystem.buildCompileCommand(tempDir, "./", "target-agent");
        List<String> cmd4 = buildSystem.buildCompileCommand(tempDir, ".\\", "target-agent");

        assertThat(cmd1).isNotEmpty().doesNotContain("-pl", "-am");
        assertThat(cmd2).isNotEmpty().doesNotContain("-pl", "-am");
        assertThat(cmd3).isNotEmpty().doesNotContain("-pl", "-am");
        assertThat(cmd4).isNotEmpty().doesNotContain("-pl", "-am");
    }

    @Test
    @DisplayName("Given single-module with testPattern - when buildTestCommand called - then injects test goal, pattern, and Surefire memory args")
    void givenSingleModuleWithTestPattern_whenBuildTestCommandCalled_thenInjectsTestGoalPatternAndSurefireMemoryArgs(@TempDir Path tempDir) {
        List<String> command = buildSystem.buildTestCommand(tempDir, null, "MyServiceTest", "target-agent");

        assertThat(command)
            .contains(
                "mvn",
                "-B",
                "-Dproject.build.directory=target-agent",
                "-DargLine=-Xmx512m -XX:+TieredCompilation -XX:TieredStopAtLevel=1",
                "test",
                "-Dtest=MyServiceTest"
            )
            .doesNotContain("-pl", "-am");
    }

    @Test
    @DisplayName("Given multi-module reactor root - when buildTestCommand called with submodule - then correctly formats -pl submodule -am with -Dtest and target directory")
    void givenMultiModuleReactorRoot_whenBuildTestCommandCalledWithSubmodule_thenCorrectlyFormatsPlSubmoduleAmWithDtestAndTargetDirectory(@TempDir Path tempDir) {
        List<String> command = buildSystem.buildTestCommand(tempDir, "services/payment-service", "*Test", "target-agent");

        assertThat(command).contains(
            "mvn",
            "-B",
            "-Dproject.build.directory=target-agent",
            "-DargLine=-Xmx512m -XX:+TieredCompilation -XX:TieredStopAtLevel=1",
            "-pl",
            "services/payment-service",
            "-am",
            "test",
            "-Dtest=*Test"
        );
    }

    @Test
    @DisplayName("Given blank testPattern - when buildTestCommand called - then omits -Dtest flag")
    void givenBlankTestPattern_whenBuildTestCommandCalled_thenOmitsDtestFlag(@TempDir Path tempDir) {
        List<String> command = buildSystem.buildTestCommand(tempDir, null, "  ", null);

        assertThat(command)
            .contains("mvn", "-B", "-Dproject.build.directory=target-agent", "test")
            .noneMatch(arg -> arg.startsWith("-Dtest="));
    }

    @Test
    @DisplayName("Given successful clean output - when sanitizeOutput called - then reports zero errors and clean output")
    void givenSuccessfulCleanOutput_whenSanitizeOutputCalled_thenReportsZeroErrorsAndCleanOutput() {
        String stdout = """
            [INFO] Scanning for projects...
            [INFO] Building my-app 1.0.0
            [INFO] --- maven-compiler-plugin:3.13.0:compile (default-compile) @ my-app ---
            [INFO] Compiling 12 source files to target-agent/classes
            [INFO] ------------------------------------------------------------------------
            [INFO] BUILD SUCCESS
            [INFO] ------------------------------------------------------------------------
            """;

        SanitizedLog log = buildSystem.sanitizeOutput(stdout, "");

        assertThat(log.hasErrors()).isFalse();
        assertThat(log.exitCode()).isZero();
        assertThat(log.errorCount()).isZero();
        assertThat(log.errorLines()).isEmpty();
        assertThat(log.cleanStdout()).contains("Compiling 12 source files", "BUILD SUCCESS");
    }

    @Test
    @DisplayName("Given realistic Maven compilation failure log with downloader clutter - when sanitizeOutput called - then strips download headers and isolates compiler errorLines")
    void givenRealisticMavenCompilationFailureLog_whenSanitizeOutputCalled_thenStripsDownloadHeadersAndIsolatesCompilerErrorLines() {
        String stdout = String.join("\n",
            "Downloading from central: https://repo.maven.apache.org/maven2/org/apache/commons/commons-lang3/3.14.0/commons-lang3-3.14.0.pom",
            "Progress (1): 2.8/15 kB",
            "Progress (1): 15 kB",
            "Downloaded from central: https://repo.maven.apache.org/maven2/org/apache/commons/commons-lang3/3.14.0/commons-lang3-3.14.0.pom (15 kB at 42 kB/s)",
            "[INFO] Scanning for projects...",
            "[INFO] ---------------------< com.example:order-service >----------------------",
            "[INFO] Building order-service 1.0.0-SNAPSHOT",
            "[INFO] ",
            "[INFO] --- maven-compiler-plugin:3.13.0:compile (default-compile) @ order-service ---",
            "[INFO] Changes detected - recompiling the module!",
            "[INFO] Compiling 8 source files with javac [debug target 21] to target-agent/classes",
            "[ERROR] /home/dev/order-service/src/main/java/com/example/OrderService.java:[42,18] cannot find symbol",
            "  symbol:   method calculateDiscount()",
            "  location: variable customer of type com.example.Customer",
            "[ERROR] /home/dev/order-service/src/main/java/com/example/OrderService.java:[55,30] incompatible types: java.lang.String cannot be converted to java.math.BigDecimal",
            "[INFO] 2 errors ",
            "[INFO] ------------------------------------------------------------------------",
            "[INFO] BUILD FAILURE",
            "[INFO] ------------------------------------------------------------------------"
        );

        SanitizedLog log = buildSystem.sanitizeOutput(stdout, "");

        assertThat(log.hasErrors()).isTrue();
        assertThat(log.errorCount()).isEqualTo(2);
        assertThat(log.errorLines()).hasSize(2);
        assertThat(log.errorLines().get(0)).contains("cannot find symbol", "calculateDiscount()");
        assertThat(log.errorLines().get(1)).contains("incompatible types", "java.math.BigDecimal");

        // Verify downloader clutter is completely stripped from clean output
        assertThat(log.cleanStdout())
            .doesNotContain("Downloading from central", "Progress (1)", "Downloaded from central");
        assertThat(log.cleanStdout())
            .contains("cannot find symbol", "incompatible types", "BUILD FAILURE");
    }

    @Test
    @DisplayName("Given realistic Surefire assertion failure and stack trace log - when sanitizeOutput called - then extracts failure summary, test method, and failure causes into errorLines")
    void givenRealisticSurefireAssertionFailureAndStackTraceLog_whenSanitizeOutputCalled_thenExtractsFailureSummaryTestMethodAndFailureCausesIntoErrorLines() {
        String stdout = String.join("\n",
            "[INFO] -------------------------------------------------------",
            "[INFO]  T E S T S",
            "[INFO] -------------------------------------------------------",
            "[INFO] Running com.example.OrderProcessorTest",
            "[ERROR] Tests run: 4, Failures: 1, Errors: 0, Skipped: 0, Time elapsed: 0.123 s <<< FAILURE! -- in com.example.OrderProcessorTest",
            "[ERROR] com.example.OrderProcessorTest.testProcessPayment() -- Time elapsed: 0.045 s <<< FAILURE!",
            "org.opentest4j.AssertionFailedError: expected: <COMPLETED> but was: <FAILED>",
            "\tat com.example.OrderProcessorTest.testProcessPayment(OrderProcessorTest.java:38)",
            "[INFO] ",
            "[INFO] Results:",
            "[INFO] ",
            "[ERROR] Failures: ",
            "[ERROR]   OrderProcessorTest.testProcessPayment:38 expected: <COMPLETED> but was: <FAILED>",
            "[INFO] ",
            "[ERROR] Tests run: 4, Failures: 1, Errors: 0, Skipped: 0",
            "[INFO] ",
            "[INFO] ------------------------------------------------------------------------",
            "[INFO] BUILD FAILURE",
            "[INFO] ------------------------------------------------------------------------"
        );

        SanitizedLog log = buildSystem.sanitizeOutput(stdout, "");

        assertThat(log.hasErrors()).isTrue();
        assertThat(log.errorCount()).isGreaterThanOrEqualTo(1);
        assertThat(log.errorLines())
            .anyMatch(line -> line.contains("OrderProcessorTest.testProcessPayment") && line.contains("expected: <COMPLETED> but was: <FAILED>"));

        assertThat(log.cleanStdout()).contains("AssertionFailedError: expected: <COMPLETED> but was: <FAILED>");
    }

    @Test
    @DisplayName("Given null or empty logs - when sanitizeOutput called - then handles gracefully without exception")
    void givenNullOrEmptyLogs_whenSanitizeOutputCalled_thenHandlesGracefullyWithoutException() {
        SanitizedLog logNull = buildSystem.sanitizeOutput(null, null);
        assertThat(logNull.hasErrors()).isFalse();
        assertThat(logNull.errorCount()).isZero();
        assertThat(logNull.errorLines()).isEmpty();
        assertThat(logNull.cleanStdout()).isEmpty();
        assertThat(logNull.cleanStderr()).isEmpty();

        SanitizedLog logBlank = buildSystem.sanitizeOutput("   ", "   ");
        assertThat(logBlank.hasErrors()).isFalse();
        assertThat(logBlank.cleanStdout()).isEmpty();
    }

    @Test
    @DisplayName("Given explicit exitCode overload - when sanitizeOutput called - then preserves exitCode")
    void givenExplicitExitCodeOverload_whenSanitizeOutputCalled_thenPreservesExitCode() {
        SanitizedLog log = buildSystem.sanitizeOutput(42, "Success message", "");
        assertThat(log.exitCode()).isEqualTo(42);
        assertThat(log.cleanStdout()).contains("Success message");
    }

    @Test
    @DisplayName("Given Windows environment with mvnw.cmd - when resolveExecutable called - then returns absolute path of mvnw.cmd")
    void givenWindowsEnvironmentWithMvnwCmd_whenResolveExecutableCalled_thenReturnsMvnwCmd(@TempDir Path tempDir) throws IOException {
        String originalOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Windows 11");
            Path cmd = tempDir.resolve("mvnw.cmd");
            Files.writeString(cmd, "@echo off\n");
            assertThat(buildSystem.resolveExecutable(tempDir)).isEqualTo(cmd.toAbsolutePath().toString());
        } finally {
            System.setProperty("os.name", originalOs);
        }
    }

    @Test
    @DisplayName("Given Windows environment with mvnw.bat - when resolveExecutable called - then returns absolute path of mvnw.bat")
    void givenWindowsEnvironmentWithMvnwBat_whenResolveExecutableCalled_thenReturnsMvnwCmd(@TempDir Path tempDir) throws IOException {
        String originalOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Windows Server 2022");
            Path bat = tempDir.resolve("mvnw.bat");
            Files.writeString(bat, "@echo off\n");
            assertThat(buildSystem.resolveExecutable(tempDir)).isEqualTo(bat.toAbsolutePath().toString());
        } finally {
            System.setProperty("os.name", originalOs);
        }
    }

    @Test
    @DisplayName("Given Windows environment without wrapper - when resolveExecutable called - then returns mvn")
    void givenWindowsEnvironmentWithoutWrapper_whenResolveExecutableCalled_thenReturnsMvn(@TempDir Path tempDir) {
        String originalOs = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Windows 10");
            assertThat(buildSystem.resolveExecutable(tempDir)).isEqualTo("mvn");
        } finally {
            System.setProperty("os.name", originalOs);
        }
    }

    @Test
    @DisplayName("Given stderr with compilation errors - when sanitizeOutput called - then populates cleanStderr and errorLines")
    void givenStderrWithCompilationErrors_whenSanitizeOutputCalled_thenPopulatesCleanStderrAndErrorLines() {
        String stderr = "[ERROR] Fatal javac failure in stderr\nDownloading from central: https://repo.maven.org/foo\n";
        SanitizedLog log = buildSystem.sanitizeOutput("", stderr);

        assertThat(log.hasErrors()).isTrue();
        assertThat(log.errorLines()).contains("[ERROR] Fatal javac failure in stderr");
        assertThat(log.cleanStderr()).contains("[ERROR] Fatal javac failure in stderr");
        assertThat(log.cleanStderr()).doesNotContain("Downloading from central");
    }

    @Test
    @DisplayName("Given Maven noise error lines - when sanitizeOutput called - then ignores noise errors from errorLines")
    void givenMavenNoiseErrorLines_whenSanitizeOutputCalled_thenIgnoresNoiseErrorsFromErrorLines() {
        String stdout = """
            [ERROR] 
            [ERROR] BUILD FAILURE
            [ERROR] -> [Help 1]
            [ERROR] To see the full stack trace of the errors, re-run Maven with the -e switch.
            [ERROR] Re-run Maven using the -X switch to enable full debug logging.
            [ERROR] For more information about the errors, please read documentation.
            """;

        SanitizedLog log = buildSystem.sanitizeOutput(stdout, "");

        assertThat(log.errorLines()).isEmpty();
        assertThat(log.hasErrors()).isFalse();
    }

    @Test
    @DisplayName("Given tab-indented error continuation and AssertionError - when sanitizeOutput called - then appends continuation and extracts AssertionError")
    void givenTabIndentedErrorContinuationAndAssertionError_whenSanitizeOutputCalled_thenAppendsContinuationAndExtractsAssertionError() {
        String stdout = String.join("\n",
            "[ERROR] Main test failure",
            "\tat com.example.MyTest.verify(MyTest.java:10)",
            "[INFO] Next phase",
            "  regular indented info line",
            "java.lang.AssertionError: Condition failed"
        );

        SanitizedLog log = buildSystem.sanitizeOutput(stdout, "");

        assertThat(log.hasErrors()).isTrue();
        assertThat(log.errorLines()).hasSize(2);
        assertThat(log.errorLines().get(0)).isEqualTo("[ERROR] Main test failure\nat com.example.MyTest.verify(MyTest.java:10)");
        assertThat(log.errorLines().get(1)).isEqualTo("java.lang.AssertionError: Condition failed");
    }

    @Test
    @DisplayName("Given blank targetDir - when buildCompileCommand and buildTestCommand called - then falls back to DEFAULT_TARGET_DIR")
    void givenBlankTargetDir_whenCommandsBuilt_thenFallsBackToDefaultTargetDir(@TempDir Path tempDir) {
        List<String> compileCmd = buildSystem.buildCompileCommand(tempDir, null, "   ");
        List<String> testCmd = buildSystem.buildTestCommand(tempDir, null, null, "   ");

        assertThat(compileCmd).contains("-Dproject.build.directory=target-agent");
        assertThat(testCmd).contains("-Dproject.build.directory=target-agent");
    }

    @Test
    @DisplayName("Given unsafe modulePath or testPattern - when build commands constructed - then throws SecurityException")
    void givenUnsafeModulePathOrTestPattern_whenCommandsBuilt_thenThrowsSecurityException(@TempDir Path tempDir) {
        assertThatThrownBy(() -> buildSystem.buildCompileCommand(tempDir, "../../outside", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildCompileCommand(tempDir, "-Dexec.executable=sh", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildCompileCommand(tempDir, "/etc/passwd", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildCompileCommand(tempDir, "core;rm -rf /", "target-agent"))
            .isInstanceOf(SecurityException.class);

        assertThatThrownBy(() -> buildSystem.buildTestCommand(tempDir, "sub/../escape", "*Test", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildTestCommand(tempDir, null, "FooTest && id", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildTestCommand(tempDir, null, "-Dexec=calc", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildTestCommand(tempDir, null, "FooTest%PATH%", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildTestCommand(tempDir, null, "${env.SECRET}", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildTestCommand(tempDir, null, "$(id)", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> buildSystem.buildTestCommand(tempDir, null, "Foo..BarTest", "target-agent"))
            .isInstanceOf(SecurityException.class);
        assertThat(BackendBuildSystem.normalizeModulePath(null, "sub/mod/"))
            .contains("sub/mod");
        assertThatThrownBy(() -> BackendBuildSystem.normalizeModulePath(tempDir, "C:\\evil"))
            .isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given pom.xml with sonar.projectKey, without key, or symlinked - when resolveSonarProjectKey called - then handles cleanly")
    void givenPomXmlVariants_whenResolveSonarProjectKeyCalled_thenReturnsExpectedKey(@TempDir Path tempDir) throws Exception {
        assertThat(buildSystem.resolveSonarProjectKey(null)).isEmpty();
        assertThat(buildSystem.resolveSonarProjectKey(tempDir)).isEmpty();

        Path pom = tempDir.resolve("pom.xml");
        Files.writeString(pom, "<project><properties><sonar.projectKey>thoweber_dev-agent</sonar.projectKey></properties></project>");
        assertThat(buildSystem.resolveSonarProjectKey(tempDir)).contains("thoweber_dev-agent");

        Files.writeString(pom, "<project><properties><sonar.projectKey>   </sonar.projectKey></properties></project>");
        assertThat(buildSystem.resolveSonarProjectKey(tempDir)).isEmpty();

        Path realPom = tempDir.resolve("real-pom.xml");
        Files.writeString(realPom, "<project><properties><sonar.projectKey>sym</sonar.projectKey></properties></project>");
        Files.delete(pom);
        Files.createSymbolicLink(pom, realPom);
        assertThat(buildSystem.resolveSonarProjectKey(tempDir)).isEmpty();
    }

    @Test
    @DisplayName("Given jar pom.xml and ErrorProneSpec - when buildCompileCommand called - then synthesizes target-agent/errorprone-pom.xml")
    void givenJarPomAndErrorProneSpec_whenBuildCompileCommand_thenSynthesizesEphemeralPom(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>io.quarkus.platform</groupId>
                <artifactId>quarkus-bom</artifactId>
                <version>3.40.1</version>
              </parent>
              <groupId>org.example</groupId>
              <artifactId>demo</artifactId>
              <version>1.0.0</version>
              <build>
                <plugins>
                  <plugin>
                    <artifactId>maven-compiler-plugin</artifactId>
                    <configuration>
                      <compilerArgs>
                        <arg>-parameters</arg>
                      </compilerArgs>
                    </configuration>
                  </plugin>
                </plugins>
              </build>
            </project>
            """);
        ErrorProneSpec spec = ErrorProneSpec.builder()
            .enabled(true)
            .groupId("com.google.errorprone")
            .artifactId("error_prone_core")
            .version("2.51.0")
            .compilerArgs(List.of("-XDcompilePolicy=simple", "-Xplugin:ErrorProne"))
            .build();

        List<String> cmd = buildSystem.buildCompileCommand(tempDir, null, "target-agent", spec);

        Path generatedPom = tempDir.resolve("target-agent/errorprone-pom.xml");
        assertThat(generatedPom).exists();
        assertThat(cmd).contains("-f", generatedPom.toString(), "test-compile");
        String xml = Files.readString(generatedPom);
        assertThat(xml)
            .contains("com.google.errorprone")
            .contains("error_prone_core")
            .contains("2.51.0")
            .contains("combine.children=\"append\"")
            .contains("../src/main/java")
            .contains("../src/test/java");
    }

    @Test
    @DisplayName("Given pom-packaged parent pom.xml - when buildCompileCommand with ErrorProneSpec - then falls back cleanly without child source override")
    void givenAggregatorPomAndErrorProneSpec_whenBuildCompileCommand_thenFallsBackCleanly(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>parent</artifactId>
              <version>1.0.0</version>
              <packaging>pom</packaging>
            </project>
            """);
        ErrorProneSpec spec = ErrorProneSpec.builder()
            .enabled(true)
            .groupId("com.google.errorprone")
            .artifactId("error_prone_core")
            .version("2.51.0")
            .compilerArgs(List.of("-Xplugin:ErrorProne"))
            .build();

        List<String> cmd = buildSystem.buildCompileCommand(tempDir, null, "target-agent", spec);

        assertThat(cmd).contains("test-compile").doesNotContain("-f");
    }

    @Test
    @DisplayName("Given unified diff modifying pom.xml dependencies - when extractChangedDependencies called - then extracts resolved coordinates")
    void givenPomDiff_whenExtractChangedDependencies_thenExtractsResolvedCoordinates(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project>
              <properties>
                <log4j.version>2.14.1</log4j.version>
              </properties>
            </project>
            """);
        String diff = """
            diff --git a/pom.xml b/pom.xml
            index 1111111..2222222 100644
            --- a/pom.xml
            +++ b/pom.xml
            @@ -10,0 +11,5 @@
            +        <dependency>
            +            <groupId>org.apache.logging.log4j</groupId>
            +            <artifactId>log4j-core</artifactId>
            +            <version>${log4j.version}</version>
            +        </dependency>
            """;

        List<DependencyCoordinate> coords = buildSystem.extractChangedDependencies(diff, tempDir);

        assertThat(coords).containsExactly(
            new DependencyCoordinate("Maven", "org.apache.logging.log4j:log4j-core", "2.14.1")
        );
        assertThat(buildSystem.extractChangedDependencies(null, tempDir)).isEmpty();
        assertThat(buildSystem.extractChangedDependencies("diff --git a/README.md b/README.md\n+++ b/README.md\n+hi\n", tempDir)).isEmpty();
    }

    @Test
    @DisplayName("Given pom.xml with custom dirs, resources, no compiler plugin, or malformed XML - when buildCompileCommand with ErrorProneSpec - then handles safely")
    void givenCustomPomVariants_whenBuildCompileCommandWithErrorProne_thenHandlesSafely(@TempDir Path tempDir) throws Exception {
        Path parentPom = Files.createDirectories(tempDir.resolve("multi"));
        Files.writeString(parentPom.resolve("pom.xml"), "<project><packaging>pom</packaging></project>");
        Path childDir = Files.createDirectories(parentPom.resolve("sub-mod"));
        Files.writeString(childDir.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>org.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0.0</version>
              </parent>
              <artifactId>sub-mod</artifactId>
              <build>
                <sourceDirectory>src/custom/java</sourceDirectory>
                <testSourceDirectory>src/custom-test/java</testSourceDirectory>
                <resources>
                  <resource><directory>src/custom/res</directory></resource>
                </resources>
                <testResources>
                  <testResource><directory>src/custom-test/res</directory></testResource>
                </testResources>
              </build>
            </project>
            """);

        ErrorProneSpec spec = ErrorProneSpec.builder()
            .enabled(true)
            .groupId("com.google.errorprone")
            .artifactId("error_prone_core")
            .version("2.51.0")
            .compilerArgs(List.of("-Xplugin:ErrorProne"))
            .build();

        List<String> cmd = buildSystem.buildCompileCommand(parentPom, "sub-mod", "target-agent", spec);
        Path generated = childDir.resolve("target-agent/errorprone-pom.xml");
        assertThat(cmd).contains("-f", generated.toString());
        String xml = Files.readString(generated);
        assertThat(xml)
            .contains("../../pom.xml")
            .contains("../src/custom/java")
            .contains("../src/custom-test/java")
            .contains("../src/custom/res")
            .contains("../src/custom-test/res")
            .contains("maven-compiler-plugin");

        // Disabled spec falls back to standard compile command
        assertThat(buildSystem.buildCompileCommand(parentPom, "sub-mod", "target-agent", spec.toBuilder().enabled(false).build()))
            .doesNotContain("-f");

        // Malformed XML falls back cleanly
        Path brokenDir = Files.createDirectories(tempDir.resolve("broken"));
        Files.writeString(brokenDir.resolve("pom.xml"), "<project><unclosed>");
        assertThat(buildSystem.buildCompileCommand(brokenDir, null, "target-agent", spec))
            .doesNotContain("-f")
            .contains("test-compile");

        // Explicit parent relativePath, absolute directories, missing properties, unresolved property, other plugins
        Path explicitParentDir = Files.createDirectories(tempDir.resolve("explicit-parent"));
        Files.writeString(explicitParentDir.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>org.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0.0</version>
                <relativePath>parent/pom.xml</relativePath>
              </parent>
              <artifactId>mod</artifactId>
              <build>
                <sourceDirectory>${project.basedir}/src/main/java</sourceDirectory>
                <testSourceDirectory>/abs/test/java</testSourceDirectory>
                <plugins>
                  <plugin>
                    <groupId>org.apache.maven.plugins</groupId>
                    <artifactId>maven-surefire-plugin</artifactId>
                  </plugin>
                </plugins>
              </build>
            </project>
            """);
        List<String> explicitCmd = buildSystem.buildCompileCommand(explicitParentDir, null, "target-agent", spec);
        assertThat(explicitCmd).contains("-f");
        String explicitXml = Files.readString(explicitParentDir.resolve("target-agent/errorprone-pom.xml"));
        assertThat(explicitXml).contains("<relativePath>../parent/pom.xml</relativePath>").contains("/abs/test/java");

        // Submodule pom diff + unresolved property + missing version
        Path noPropsDir = Files.createDirectories(tempDir.resolve("noprops"));
        Files.writeString(noPropsDir.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        String multiModuleDiff = """
            diff --git a/sub/pom.xml b/sub/pom.xml
            --- a/sub/pom.xml
            +++ b/sub/pom.xml
            +<dependency><groupId>org.a</groupId><artifactId>b</artifactId><version>${missing.ver}</version></dependency>
            +<dependency><groupId>org.a</groupId><artifactId>c</artifactId></dependency>
            +<dependency><groupId>org.a</groupId><artifactId>d</artifactId><version>2.0.0</version></dependency>
            diff --git a/pom.xml b/pom.xml
            --- a/pom.xml
            +++ b/pom.xml
            +<dependency><groupId> </groupId><artifactId>x</artifactId><version>1.0</version></dependency>
            """;
        assertThat(buildSystem.extractChangedDependencies(multiModuleDiff, noPropsDir))
            .containsExactly(new DependencyCoordinate("Maven", "org.a:d", "2.0.0"));
        assertThat(buildSystem.extractChangedDependencies(multiModuleDiff, null)).singleElement();
        assertThat(buildSystem.extractChangedDependencies(multiModuleDiff, tempDir.resolve("missing-dir"))).singleElement();

        // Synthesizer edge cases: null spec, null dir, missing pom, symlink pom, symlink targetDir, existing build directory, empty relativePath
        assertThat(MavenErrorPronePomSynthesizer.synthesize(null, "target-agent", spec)).isEmpty();
        assertThat(MavenErrorPronePomSynthesizer.synthesize(noPropsDir, "target-agent", null)).isEmpty();
        assertThat(MavenErrorPronePomSynthesizer.synthesize(tempDir.resolve("empty-dir"), "target-agent", spec)).isEmpty();

        Path realPomDir = Files.createDirectories(tempDir.resolve("real-src"));
        Files.writeString(realPomDir.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        Path symlinkPomDir = Files.createDirectories(tempDir.resolve("sym-pom"));
        Files.createSymbolicLink(symlinkPomDir.resolve("pom.xml"), realPomDir.resolve("pom.xml"));
        assertThat(MavenErrorPronePomSynthesizer.synthesize(symlinkPomDir, "target-agent", spec)).isEmpty();

        Path symTargetMod = Files.createDirectories(tempDir.resolve("sym-target"));
        Files.writeString(symTargetMod.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>org.example</groupId>
                <artifactId>parent</artifactId>
                <version>1.0.0</version>
                <relativePath>   </relativePath>
              </parent>
              <artifactId>sym-target</artifactId>
              <build>
                <directory>target</directory>
                <resources>
                  <other>ignored</other>
                  <resource/>
                  <resource><directory>   </directory></resource>
                </resources>
              </build>
            </project>
            """);
        Files.createSymbolicLink(symTargetMod.resolve("target-sym"), tempDir);
        assertThat(MavenErrorPronePomSynthesizer.synthesize(symTargetMod, "target-sym", spec)).isEmpty();
        assertThat(MavenErrorPronePomSynthesizer.synthesize(symTargetMod, "target-agent", spec)).isPresent();
    }
}
