package guru.thomasweber.devagent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkspacePatternValidatorTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given blank, absolute, or traversal patterns - when validatePattern - then throws SecurityException")
    void givenUnsafePatterns_whenValidatePattern_thenThrowsSecurityException() {
        assertThatThrownBy(() -> WorkspacePatternValidator.validatePattern("   "))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> WorkspacePatternValidator.validatePattern("/etc/passwd"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> WorkspacePatternValidator.validatePattern("src/../../secret"))
            .isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given double-star pattern - when expandZeroLevelDoubleStarPatterns - then expands nested and zero-level")
    void givenDoubleStarPattern_whenExpand_thenIncludesZeroLevel() {
        assertThat(WorkspacePatternValidator.expandZeroLevelDoubleStarPatterns("src/**/*.java"))
            .containsExactly("src/**/*.java", "src/*.java");
        assertThat(WorkspacePatternValidator.findFirstWildcard("src/main/*.java")).isEqualTo(9);
        assertThat(WorkspacePatternValidator.findFirstWildcard("src/main/Foo.java")).isEqualTo(-1);
    }

    @Test
    @DisplayName("Given ignore prefixes - when isIgnored - then matches exact and child paths")
    void givenIgnorePrefixes_whenIsIgnored_thenMatchesExactAndChildren() throws IOException {
        Path targetDir = Files.createDirectories(tempDir.resolve("target-agent/classes"));
        assertThat(WorkspacePatternValidator.isIgnored(tempDir, tempDir, Set.of("target-agent"))).isFalse();
        assertThat(WorkspacePatternValidator.isIgnored(tempDir, targetDir, Set.of("target-agent"))).isTrue();
        assertThat(WorkspacePatternValidator.isIgnored(tempDir, tempDir.resolve("src"), Set.of("target-agent"))).isFalse();
    }
}
