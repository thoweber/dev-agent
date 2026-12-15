package guru.thomasweber.devagent.spi.framework;

import guru.thomasweber.devagent.model.ErrorProneSpec;
import guru.thomasweber.devagent.workspace.PathGuard;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Axis 2 SPI implementation encoding Quarkus framework conventions, CDI invariants,
 * DevServices-free inner TDD flags, and Google Error Prone static analysis coordinates.
 */
@ApplicationScoped
@RegisterForReflection
public class QuarkusConvention implements BackendFrameworkConvention {

    public static final int DEFAULT_PRIORITY = 100;
    public static final String DEFAULT_ERROR_PRONE_GROUP_ID = "com.google.errorprone";
    public static final String DEFAULT_ERROR_PRONE_ARTIFACT_ID = "error_prone_core";
    public static final String DEFAULT_ERROR_PRONE_VERSION = "2.51.0";

    private static final List<String> BASELINE_INVARIANTS = List.of(
        "Use @ApplicationScoped for stateless shared services and avoid injecting @RequestScoped beans directly into @ApplicationScoped singletons.",
        "Annotate blocking Panache, JDBC, or subprocess operations invoked from reactive endpoints with @Blocking to avoid blocking Vert.x event loops.",
        "Annotate model records, entities, and DTOs participating in serialization with @RegisterForReflection for GraalVM Mandrel native compliance.",
        "Author integration tests using @QuarkusTest with @InjectMock and programmatic QuarkusTransaction.requiringNew() boundaries."
    );

    private static final List<String> TEST_EXECUTION_FLAGS = List.of(
        "-Dquarkus.devservices.enabled=false",
        "-Dquarkus.datasource.db-kind=h2",
        "-Dquarkus.datasource.jdbc.url=jdbc:h2:mem:tdd_test;DB_CLOSE_DELAY=-1"
    );

    private static final List<String> ERROR_PRONE_COMPILER_ARGS = List.of(
        "-J--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
        "-J--add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED",
        "-J--add-exports=jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED",
        "-J--add-exports=jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED",
        "-J--add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED",
        "-J--add-exports=jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED",
        "-J--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
        "-J--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED",
        "-J--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED",
        "-J--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED",
        "-XDcompilePolicy=simple",
        "--should-stop=ifError=FLOW",
        "-XDaddTypeAnnotationsToSymbol=true",
        "-Xplugin:ErrorProne -XepDisableAllChecks -Xep:ReferenceEquality:ERROR -Xep:DeadException:ERROR -Xep:FutureReturnValueIgnored:ERROR -Xep:NullOptional:ERROR -Xep:GuardedBy:ERROR -Xep:MissingCasesInEnumSwitch:ERROR"
    );

    @Override
    public int priority() {
        return DEFAULT_PRIORITY;
    }

    @Override
    public boolean isApplicable(Path projectRoot) {
        if (isNull(projectRoot) || !Files.isDirectory(projectRoot, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        return containsQuarkusMarker(projectRoot.resolve("pom.xml"))
            || containsQuarkusMarker(projectRoot.resolve("build.gradle"))
            || containsQuarkusMarker(projectRoot.resolve("build.gradle.kts"));
    }

    @Override
    public String getFrameworkName() {
        return "Quarkus";
    }

    @Override
    public String getPersonaInstructions() {
        return "Target Quarkus conventions: enforce @ApplicationScoped vs @RequestScoped CDI boundaries, "
            + "mark blocking I/O and Panache calls with @Blocking, annotate serialized records with @RegisterForReflection, "
            + "and verify behavior with @QuarkusTest and @InjectMock.";
    }

    @Override
    public List<String> getBaselineInvariants() {
        return BASELINE_INVARIANTS;
    }

    @Override
    public List<String> getTestExecutionFlags() {
        return TEST_EXECUTION_FLAGS;
    }

    @Override
    public List<String> getOpenApiExportFlags(Path targetDir) {
        Path effectiveDir = Objects.requireNonNullElse(targetDir, Path.of("target-agent"));
        String schemaDir = effectiveDir.resolve("openapi").toString();
        return List.of(
            "-Dquarkus.smallrye-openapi.store-schema-file=true",
            "-Dquarkus.smallrye-openapi.store-schema-directory=" + schemaDir
        );
    }

    @Override
    public Optional<ErrorProneSpec> getErrorProneSpec(String versionOverride) {
        String effectiveVersion = DEFAULT_ERROR_PRONE_VERSION;
        if (nonNull(versionOverride) && !versionOverride.isBlank()) {
            effectiveVersion = versionOverride.trim();
        }
        return Optional.of(
            ErrorProneSpec.builder()
                .enabled(true)
                .groupId(DEFAULT_ERROR_PRONE_GROUP_ID)
                .artifactId(DEFAULT_ERROR_PRONE_ARTIFACT_ID)
                .version(effectiveVersion)
                .compilerArgs(ERROR_PRONE_COMPILER_ARGS)
                .build()
        );
    }

    private static boolean containsQuarkusMarker(Path buildFile) {
        if (!Files.isRegularFile(buildFile, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(buildFile)) {
            return false;
        }
        try {
            String content = PathGuard.readRegularFileBounded(buildFile, PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
            return content.contains("io.quarkus") || content.contains("quarkus-");
        } catch (IOException | SecurityException _) {
            return false;
        }
    }
}
