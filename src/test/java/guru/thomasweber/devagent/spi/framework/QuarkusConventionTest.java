package guru.thomasweber.devagent.spi.framework;

import guru.thomasweber.devagent.model.ErrorProneSpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class QuarkusConventionTest {

    private final QuarkusConvention convention = new QuarkusConvention();

    @Test
    @DisplayName("Given Quarkus pom.xml or build.gradle - when isApplicable checked - then returns true; otherwise false")
    void givenQuarkusProject_whenIsApplicable_thenDetectsMarker(@TempDir Path tempDir) throws IOException {
        assertThat(convention.isApplicable(null)).isFalse();
        assertThat(convention.isApplicable(tempDir)).isFalse();

        Path mavenDir = Files.createDirectories(tempDir.resolve("maven-quarkus"));
        Files.writeString(mavenDir.resolve("pom.xml"), """
            <project>
              <dependencies>
                <dependency>
                  <groupId>io.quarkus</groupId>
                  <artifactId>quarkus-picocli</artifactId>
                </dependency>
              </dependencies>
            </project>
            """);
        assertThat(convention.isApplicable(mavenDir)).isTrue();

        Path gradleDir = Files.createDirectories(tempDir.resolve("gradle-quarkus"));
        Files.writeString(gradleDir.resolve("build.gradle.kts"), "plugins { id(\"io.quarkus\") }");
        assertThat(convention.isApplicable(gradleDir)).isTrue();

        Path plainJavaDir = Files.createDirectories(tempDir.resolve("plain-java"));
        Files.writeString(plainJavaDir.resolve("pom.xml"), "<project><artifactId>plain</artifactId></project>");
        assertThat(convention.isApplicable(plainJavaDir)).isFalse();

        Path gradleGroovyDir = Files.createDirectories(tempDir.resolve("gradle-groovy"));
        Files.writeString(gradleGroovyDir.resolve("build.gradle"), "implementation(\"io.quarkus:quarkus-arc\")");
        assertThat(convention.isApplicable(gradleGroovyDir)).isTrue();

        Path symlinkDir = Files.createDirectories(tempDir.resolve("sym-quarkus"));
        Files.createSymbolicLink(symlinkDir.resolve("pom.xml"), mavenDir.resolve("pom.xml"));
        assertThat(convention.isApplicable(symlinkDir)).isFalse();
    }

    @Test
    @DisplayName("Given QuarkusConvention - when querying guidance, invariants, test flags, and OpenAPI flags - then returns declarative metadata")
    void givenQuarkusConvention_whenQueried_thenReturnsMetadata(@TempDir Path tempDir) {
        assertThat(convention.priority()).isEqualTo(100);
        assertThat(convention.getFrameworkName()).isEqualTo("Quarkus");
        assertThat(convention.getPersonaInstructions()).contains("@ApplicationScoped", "@Blocking", "@QuarkusTest");
        assertThat(convention.getBaselineInvariants()).isNotEmpty();
        assertThat(convention.getTestExecutionFlags()).contains(
            "-Dquarkus.devservices.enabled=false",
            "-Dquarkus.datasource.db-kind=h2"
        );
        assertThat(convention.getOpenApiExportFlags(tempDir.resolve("target-agent"))).contains(
            "-Dquarkus.smallrye-openapi.store-schema-file=true"
        );
        assertThat(convention.getOpenApiExportFlags(null)).contains(
            "-Dquarkus.smallrye-openapi.store-schema-directory=target-agent/openapi"
        );
    }

    @Test
    @DisplayName("Given default or custom Error Prone version - when getErrorProneSpec called - then returns full coordinates and compiler flags")
    void givenVersionOverride_whenGetErrorProneSpec_thenAssemblesFlags() {
        Optional<ErrorProneSpec> defaultSpec = convention.getErrorProneSpec(null);
        assertThat(defaultSpec).isPresent();
        assertThat(defaultSpec.get().enabled()).isTrue();
        assertThat(defaultSpec.get().groupId()).isEqualTo("com.google.errorprone");
        assertThat(defaultSpec.get().artifactId()).isEqualTo("error_prone_core");
        assertThat(defaultSpec.get().version()).isEqualTo("2.51.0");
        assertThat(convention.getErrorProneSpec("   ")).contains(defaultSpec.get());
        assertThat(defaultSpec.get().compilerArgs())
            .contains("-XDcompilePolicy=simple", "--should-stop=ifError=FLOW", "-XDaddTypeAnnotationsToSymbol=true")
            .anyMatch(arg -> arg.startsWith("-Xplugin:ErrorProne"))
            .anyMatch(arg -> arg.contains("com.sun.tools.javac.api=ALL-UNNAMED"));

        Optional<ErrorProneSpec> overridden = convention.getErrorProneSpec("2.53.0");
        assertThat(overridden).isPresent();
        assertThat(overridden.get().version()).isEqualTo("2.53.0");
    }
}
