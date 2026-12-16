package guru.thomasweber.devagent.spi.build;

import guru.thomasweber.devagent.model.DependencyCoordinate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MavenPomDependencyExtractorTest {

    @Test
    @DisplayName("Given unified diff adding a dependency with property version - when extractChangedDependencies called - then resolves coordinate")
    void givenNewDependencyWithProperty_whenExtracted_thenResolvesVersion(@TempDir Path tempDir) throws Exception {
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

        List<DependencyCoordinate> coords = MavenPomDependencyExtractor.extractChangedDependencies(diff, tempDir);

        assertThat(coords).containsExactly(
            new DependencyCoordinate("Maven", "org.apache.logging.log4j:log4j-core", "2.14.1")
        );
    }

    @Test
    @DisplayName("Given unified diff modifying only <version> inside existing <dependency> - when extractChangedDependencies called - then extracts updated coordinate")
    void givenExistingDependencyVersionBump_whenExtracted_thenExtractsUpdatedCoordinate(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project>
              <dependencies>
                <dependency>
                  <groupId>com.fasterxml.jackson.core</groupId>
                  <artifactId>jackson-databind</artifactId>
                  <version>2.13.0</version>
                </dependency>
                <dependency>
                  <groupId>org.slf4j</groupId>
                  <artifactId>slf4j-api</artifactId>
                  <version>2.0.9</version>
                </dependency>
              </dependencies>
            </project>
            """);
        String diff = """
            diff --git a/pom.xml b/pom.xml
            --- a/pom.xml
            +++ b/pom.xml
            @@ -4,3 +4,3 @@
                   <groupId>com.fasterxml.jackson.core</groupId>
                   <artifactId>jackson-databind</artifactId>
            -      <version>2.12.0</version>
            +      <version>2.13.0</version>
                 </dependency>
            """;

        List<DependencyCoordinate> coords = MavenPomDependencyExtractor.extractChangedDependencies(diff, tempDir);

        assertThat(coords).containsExactly(
            new DependencyCoordinate("Maven", "com.fasterxml.jackson.core:jackson-databind", "2.13.0")
        );
    }

    @Test
    @DisplayName("Given unified diff updating a <properties> version entry - when extractChangedDependencies called - then extracts referencing dependency")
    void givenPropertyVersionBump_whenExtracted_thenExtractsReferencingDependency(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("pom.xml"), """
            <project>
              <properties>
                <netty.version>4.1.108.Final</netty.version>
              </properties>
              <dependencies>
                <dependency>
                  <groupId>io.netty</groupId>
                  <artifactId>netty-codec-http</artifactId>
                  <version>${netty.version}</version>
                </dependency>
                <dependency>
                  <groupId>org.slf4j</groupId>
                  <artifactId>slf4j-api</artifactId>
                  <version>2.0.9</version>
                </dependency>
              </dependencies>
            </project>
            """);
        String diff = """
            diff --git a/pom.xml b/pom.xml
            --- a/pom.xml
            +++ b/pom.xml
            @@ -2,3 +2,3 @@
               <properties>
            -    <netty.version>4.1.94.Final</netty.version>
            +    <netty.version>4.1.108.Final</netty.version>
               </properties>
            """;

        List<DependencyCoordinate> coords = MavenPomDependencyExtractor.extractChangedDependencies(diff, tempDir);

        assertThat(coords).containsExactly(
            new DependencyCoordinate("Maven", "io.netty:netty-codec-http", "4.1.108.Final")
        );
    }

    @Test
    @DisplayName("Given submodule pom diff, unresolved property, missing version, or non-pom diff - when extracted - then filters safely")
    void givenSubmoduleAndInvalidEntries_whenExtracted_thenFiltersSafely(@TempDir Path tempDir) throws Exception {
        Path noPropsDir = Files.createDirectories(tempDir.resolve("noprops"));
        Files.writeString(noPropsDir.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        String multiModuleDiff = """
            diff --git a/sub/pom.xml b/sub/pom.xml
            --- a/sub/pom.xml
            +++ b/sub/pom.xml
            @@ -1,0 +1,3 @@
            +<dependency><groupId>org.a</groupId><artifactId>b</artifactId><version>${missing.ver}</version></dependency>
            +<dependency><groupId>org.a</groupId><artifactId>c</artifactId></dependency>
            +<dependency><groupId>org.a</groupId><artifactId>d</artifactId><version>2.0.0</version></dependency>
            diff --git a/pom.xml b/pom.xml
            --- a/pom.xml
            +++ b/pom.xml
            @@ -1,0 +1,1 @@
            +<dependency><groupId> </groupId><artifactId>x</artifactId><version>1.0</version></dependency>
            """;

        assertThat(MavenPomDependencyExtractor.extractChangedDependencies(multiModuleDiff, noPropsDir))
            .containsExactly(new DependencyCoordinate("Maven", "org.a:d", "2.0.0"));
        assertThatThrownBy(() -> MavenPomDependencyExtractor.extractChangedDependencies(multiModuleDiff, null))
            .isInstanceOf(NullPointerException.class);
        assertThat(MavenPomDependencyExtractor.extractChangedDependencies(multiModuleDiff, tempDir.resolve("missing-dir"))).singleElement();
        assertThat(MavenPomDependencyExtractor.extractChangedDependencies("   ", tempDir)).isEmpty();
        assertThat(MavenPomDependencyExtractor.extractChangedDependencies("diff --git a/README.md b/README.md\n+++ b/README.md\n+hi\n", tempDir)).isEmpty();

        // Deletion-only pom diff and path traversal pom header
        String deletionOnlyDiff = """
            diff --git a/pom.xml b/pom.xml
            --- a/pom.xml
            +++ b/pom.xml
            @@ -1,1 +1,0 @@
            -<dependency><groupId>org.a</groupId><artifactId>removed</artifactId><version>1.0.0</version></dependency>
            diff --git a/../escape/pom.xml b/../escape/pom.xml
            --- a/../escape/pom.xml
            +++ b/../escape/pom.xml
            @@ -1,0 +1,1 @@
            +<dependency><groupId>org.a</groupId><artifactId>esc</artifactId><version>1.0.0</version></dependency>
            """;
        assertThat(MavenPomDependencyExtractor.extractChangedDependencies(deletionOnlyDiff, tempDir)).isEmpty();

        Path symlinkPom = tempDir.resolve("linked/pom.xml");
        Files.createDirectories(symlinkPom.getParent());
        Files.createSymbolicLink(symlinkPom, noPropsDir.resolve("pom.xml"));
        assertThat(MavenPomDependencyExtractor.extractChangedDependencies(
            "diff --git a/linked/pom.xml b/linked/pom.xml\n+++ b/linked/pom.xml\n@@ -1,0 +1,1 @@\n+<dependency><groupId>org.a</groupId><artifactId>e</artifactId><version>1.0</version></dependency>\n",
            tempDir
        )).containsExactly(new DependencyCoordinate("Maven", "org.a:e", "1.0"));

        // Edge diff headers (short/blank +++ line, non-b/ path, context before hunk, and removed lines)
        String edgeDiff = "+++\n+++   \n context before header\n+++ pom.xml\n context before hunk\n-old line\n@@ -1,1 +1,2 @@\n context inside hunk\n+<dependency><groupId>org.a</groupId><artifactId>f</artifactId><version>3.0</version></dependency>\n";
        assertThat(MavenPomDependencyExtractor.extractChangedDependencies(edgeDiff, noPropsDir))
            .containsExactly(new DependencyCoordinate("Maven", "org.a:f", "3.0"));
        assertThat(MavenPomDependencyExtractor.extractChangedDependencies("", noPropsDir)).isEmpty();
        assertThat(MavenPomDependencyExtractor.extractChangedDependencies("diff --git a/pom.xml b/pom.xml\n+++ b/pom.xml\n", noPropsDir)).isEmpty();
    }
}
