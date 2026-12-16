package guru.thomasweber.devagent.spi.build;

import guru.thomasweber.devagent.model.ErrorProneSpec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MavenErrorPronePomSynthesizerTest {

    private static ErrorProneSpec defaultSpec() {
        return ErrorProneSpec.builder()
            .enabled(true)
            .groupId("com.google.errorprone")
            .artifactId("error_prone_core")
            .version("2.51.0")
            .compilerArgs(List.of("-XDcompilePolicy=simple", "-Xplugin:ErrorProne"))
            .build();
    }

    @Test
    @DisplayName("Given jar pom.xml and single-segment targetDir - when synthesize called - then injects Error Prone and single-parent relative paths")
    void givenJarPom_whenSynthesize_thenInjectsErrorProne(@TempDir Path tempDir) throws Exception {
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

        Optional<Path> generated = MavenErrorPronePomSynthesizer.synthesize(tempDir, "target-agent", defaultSpec());

        assertThat(generated).contains(tempDir.resolve("target-agent/errorprone-pom.xml"));
        String xml = Files.readString(generated.get());
        assertThat(xml)
            .contains("com.google.errorprone")
            .contains("error_prone_core")
            .contains("2.51.0")
            .contains("combine.children=\"append\"")
            .contains("../src/main/java")
            .contains("../src/test/java");
    }

    @Test
    @DisplayName("Given multi-segment targetDir (build/target-agent) - when synthesize called - then relativizes all directories and parent path by depth")
    void givenMultiSegmentTargetDir_whenSynthesize_thenComputesExactRelativePrefix(@TempDir Path tempDir) throws Exception {
        Path parentDir = Files.createDirectories(tempDir.resolve("multi"));
        Files.writeString(parentDir.resolve("pom.xml"), "<project><packaging>pom</packaging></project>");
        Path childDir = Files.createDirectories(parentDir.resolve("sub-mod"));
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

        Optional<Path> generated = MavenErrorPronePomSynthesizer.synthesize(childDir, "build/target-agent", defaultSpec());

        assertThat(generated).contains(childDir.resolve("build/target-agent/errorprone-pom.xml"));
        String xml = Files.readString(generated.get());
        assertThat(xml)
            .contains("<directory>../../build/target-agent</directory>")
            .contains("<relativePath>../../../pom.xml</relativePath>")
            .contains("<sourceDirectory>../../src/custom/java</sourceDirectory>")
            .contains("<testSourceDirectory>../../src/custom-test/java</testSourceDirectory>")
            .contains("<directory>../../src/custom/res</directory>")
            .contains("<directory>../../src/custom-test/res</directory>");
    }

    @Test
    @DisplayName("Given pom-packaged parent without modules - when synthesize called - then returns empty")
    void givenParentOnlyPomWithoutModules_whenSynthesize_thenReturnsEmpty(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>parent</artifactId>
              <version>1.0.0</version>
              <packaging>pom</packaging>
            </project>
            """);

        assertThat(MavenErrorPronePomSynthesizer.synthesize(tempDir, "target-agent", defaultSpec())).isEmpty();
    }

    @Test
    @DisplayName("Given pom-packaged reactor with modules - when synthesize called - then synthesizes reactor and module errorprone-pom.xml files")
    void givenReactorPomWithModules_whenSynthesize_thenSynthesizesReactorAndChildren(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>reactor-root</artifactId>
              <version>1.0.0</version>
              <packaging>pom</packaging>
              <modules>
                <module>core</module>
                <module>app</module>
              </modules>
            </project>
            """);
        Path core = Files.createDirectories(tempDir.resolve("core"));
        Files.writeString(core.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>org.example</groupId>
                <artifactId>reactor-root</artifactId>
                <version>1.0.0</version>
              </parent>
              <artifactId>core</artifactId>
            </project>
            """);
        Path app = Files.createDirectories(tempDir.resolve("app"));
        Files.writeString(app.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <parent>
                <groupId>org.example</groupId>
                <artifactId>reactor-root</artifactId>
                <version>1.0.0</version>
              </parent>
              <artifactId>app</artifactId>
            </project>
            """);

        Optional<Path> reactorPom = MavenErrorPronePomSynthesizer.synthesize(tempDir, "target-agent", defaultSpec());

        assertThat(reactorPom).contains(tempDir.resolve("target-agent/errorprone-pom.xml"));
        assertThat(core.resolve("target-agent/errorprone-pom.xml")).exists();
        assertThat(app.resolve("target-agent/errorprone-pom.xml")).exists();
        String reactorXml = Files.readString(reactorPom.get());
        assertThat(reactorXml)
            .contains("../core/target-agent/errorprone-pom.xml")
            .contains("../app/target-agent/errorprone-pom.xml");
    }

    @Test
    @DisplayName("Given explicit relativePath and property/absolute paths - when synthesize called - then preserves absolute/property paths and relativizes relativePath")
    void givenExplicitRelativePathAndAbsoluteDirs_whenSynthesize_thenHandlesCleanly(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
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

        Optional<Path> generated = MavenErrorPronePomSynthesizer.synthesize(tempDir, "target-agent", defaultSpec());

        assertThat(generated).isPresent();
        String xml = Files.readString(generated.get());
        assertThat(xml)
            .contains("<relativePath>../parent/pom.xml</relativePath>")
            .contains("${project.basedir}/src/main/java")
            .contains("/abs/test/java");
    }

    @Test
    @DisplayName("Given disabled spec, malformed XML, null args, missing pom, or symlinks - when synthesize called - then returns empty safely")
    void givenInvalidOrSymlinkInputs_whenSynthesize_thenReturnsEmptySafely(@TempDir Path tempDir) throws Exception {
        Path validDir = Files.createDirectories(tempDir.resolve("valid"));
        Files.writeString(validDir.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        ErrorProneSpec spec = defaultSpec();
        assertThatThrownBy(() -> MavenErrorPronePomSynthesizer.synthesize(null, "target-agent", spec))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> MavenErrorPronePomSynthesizer.synthesize(validDir, "target-agent", null))
            .isInstanceOf(NullPointerException.class);
        assertThat(MavenErrorPronePomSynthesizer.synthesize(validDir, "target-agent", defaultSpec().toBuilder().enabled(false).build())).isEmpty();
        assertThat(MavenErrorPronePomSynthesizer.synthesize(tempDir.resolve("missing"), "target-agent", defaultSpec())).isEmpty();

        Path brokenDir = Files.createDirectories(tempDir.resolve("broken"));
        Files.writeString(brokenDir.resolve("pom.xml"), "<project><unclosed>");
        assertThat(MavenErrorPronePomSynthesizer.synthesize(brokenDir, "target-agent", defaultSpec())).isEmpty();

        Path symlinkPomDir = Files.createDirectories(tempDir.resolve("sym-pom"));
        Files.createSymbolicLink(symlinkPomDir.resolve("pom.xml"), validDir.resolve("pom.xml"));
        assertThat(MavenErrorPronePomSynthesizer.synthesize(symlinkPomDir, "target-agent", defaultSpec())).isEmpty();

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
        assertThat(MavenErrorPronePomSynthesizer.synthesize(symTargetMod, "target-sym", defaultSpec())).isEmpty();
        assertThat(MavenErrorPronePomSynthesizer.synthesize(symTargetMod, "target-agent", defaultSpec())).isPresent();
    }

    @Test
    @DisplayName("Given pom with non-compiler plugin preceding compiler plugin - when synthesized - then locates existing compiler plugin")
    void givenNonCompilerPluginFirst_whenSynthesize_thenFindsCompilerPlugin(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>app</artifactId>
              <version>1.0.0</version>
              <build>
                <plugins>
                  <plugin>
                    <artifactId>maven-surefire-plugin</artifactId>
                  </plugin>
                  <plugin>
                    <artifactId>maven-compiler-plugin</artifactId>
                  </plugin>
                </plugins>
              </build>
            </project>
            """);

        Optional<Path> generated = MavenErrorPronePomSynthesizer.synthesize(tempDir, "target-agent", defaultSpec());

        assertThat(generated).isPresent();
        String xml = Files.readString(generated.get());
        assertThat(xml).contains("<compilerArgs combine.children=\"append\">");
    }

    @Test
    @DisplayName("Given reactor with invalid, missing, and valid modules - when synthesized - then skips invalid/missing and synthesizes valid")
    void givenReactorWithMixedModules_whenSynthesize_thenSkipsInvalidModules(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>reactor</artifactId>
              <version>1.0.0</version>
              <packaging>pom</packaging>
              <modules>
                <module>   </module>
                <module>missing-mod</module>
                <module>valid-mod</module>
                <ignored/>
              </modules>
            </project>
            """);
        Path validMod = Files.createDirectories(tempDir.resolve("valid-mod"));
        Files.writeString(validMod.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <parent><groupId>org.example</groupId><artifactId>reactor</artifactId><version>1.0.0</version></parent>
              <artifactId>valid-mod</artifactId>
            </project>
            """);

        Optional<Path> reactorEp = MavenErrorPronePomSynthesizer.synthesize(tempDir, "target-agent", defaultSpec());
        assertThat(reactorEp).isPresent();
        assertThat(Files.readString(reactorEp.get())).contains("valid-mod/target-agent/errorprone-pom.xml");

        // Escape module triggers SecurityException and fails closed to empty
        Path escapeReactor = Files.createDirectories(tempDir.resolve("escape-reactor"));
        Files.writeString(escapeReactor.resolve("pom.xml"), """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>org.example</groupId>
              <artifactId>esc</artifactId>
              <version>1.0.0</version>
              <packaging>pom</packaging>
              <modules><module>../valid-mod</module></modules>
            </project>
            """);
        assertThat(MavenErrorPronePomSynthesizer.synthesize(escapeReactor, "target-agent", defaultSpec())).isEmpty();
    }
}
