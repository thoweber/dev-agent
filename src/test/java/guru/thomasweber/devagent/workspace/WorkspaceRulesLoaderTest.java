package guru.thomasweber.devagent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkspaceRulesLoaderTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given default .agents/rules markdown files - when loaded - then returns combined rules context")
    void givenDefaultRulesFiles_whenLoaded_thenReturnsCombinedContext() throws IOException {
        Path rulesDir = Files.createDirectories(tempDir.resolve(".agents/rules"));
        Files.writeString(rulesDir.resolve("01-rules.md"), "# Rule\nAlways use AssertJ.\n");
        WorkspaceRulesLoader loader = new WorkspaceRulesLoader();

        assertThat(loader.loadRulesContext(tempDir)).contains("Always use AssertJ.");
        assertThatThrownBy(() -> loader.loadRulesContext(null)).isInstanceOf(NullPointerException.class);
        assertThat(loader.loadRulesContext(tempDir.resolve("missing"))).isEmpty();
        assertThat(loader.loadRulesContext(rulesDir.resolve("01-rules.md"))).isEmpty();
    }

    @Test
    @DisplayName("Given oversized rules and symlinks - when loaded - then enforces 6000 char bound and rejects symlinks")
    void givenOversizedRulesAndSymlink_whenLoaded_thenBoundsAndRejectsSymlink(@TempDir Path otherDir) throws IOException {
        Path rulesDir = Files.createDirectories(otherDir.resolve(".agents/rules"));
        Files.writeString(rulesDir.resolve("01-large.md"), "R".repeat(7000));
        Files.writeString(rulesDir.resolve("02-extra.md"), "extra");
        Files.writeString(rulesDir.resolve("ignore.txt"), "ignored");
        WorkspaceRulesLoader loader = new WorkspaceRulesLoader();

        assertThat(loader.loadRulesContext(otherDir)).hasSize(6000);

        Files.createSymbolicLink(rulesDir.resolve("03-link.md"), rulesDir.resolve("02-extra.md"));
        assertThatThrownBy(() -> loader.loadRulesContext(otherDir))
            .isInstanceOf(SecurityException.class);

        Path symlinkProject = Files.createDirectories(tempDir.resolve("sym-proj/.agents"));
        Files.createSymbolicLink(symlinkProject.resolve("rules"), rulesDir);
        Path symlinkRoot = tempDir.resolve("sym-proj");
        assertThatThrownBy(() -> loader.loadRulesContext(symlinkRoot))
            .isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given custom knowledge.rules-paths YAML config - when loaded - then loads non-ADR globs or falls back")
    void givenCustomRulesPaths_whenLoaded_thenFollowsYamlAndExcludesAdrs(@TempDir Path customProject) throws IOException {
        Files.createDirectories(customProject.resolve(".agents"));
        Files.writeString(customProject.resolve(".agents/dev-agent.yaml"), """
            agent:
              knowledge:
                rules-paths:
                  - "guidelines/**/*.md"
                  - "docs/adr/*.md"
            """);
        Files.createDirectories(customProject.resolve("guidelines/sub"));
        Files.writeString(
            customProject.resolve("guidelines/sub/01-custom.md"),
            "# Custom Nested Rule\nsecret=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234\n"
        );
        Files.createDirectories(customProject.resolve("docs/adr"));
        Files.writeString(customProject.resolve("docs/adr/ADR-001.md"), "# Excluded from rules block");

        WorkspaceRulesLoader loader = new WorkspaceRulesLoader();
        String loaded = loader.loadRulesContext(customProject);

        assertThat(loaded)
            .contains("Custom Nested Rule")
            .doesNotContain("Excluded from rules block", "ghp_1234567890");

        Files.writeString(customProject.resolve(".agents/dev-agent.yaml"), """
            agent:
              knowledge:
                rules-paths:
                  - "   "
                  - "docs/adr/*.md"
            """);
        Files.createDirectories(customProject.resolve(".agents/rules"));
        Files.writeString(customProject.resolve(".agents/rules/01-fallback.md"), "# Default Fallback Rule");

        assertThat(loader.loadRulesContext(customProject)).contains("Default Fallback Rule");
    }

    @Test
    @DisplayName("Given exact 6000-char rule file plus extra file and unreadable rule file - when loaded - then truncates cleanly and logs IO error")
    void givenExactBudgetAndUnreadableRuleFile_whenLoaded_thenHandlesEdgeCases(@TempDir Path edgeDir) throws IOException {
        Path rulesDir = Files.createDirectories(edgeDir.resolve(".agents/rules"));
        Files.writeString(rulesDir.resolve("01-exact.md"), "E".repeat(6000));
        Files.writeString(rulesDir.resolve("02-extra.md"), "never appended");

        WorkspaceRulesLoader loader = new WorkspaceRulesLoader();
        assertThat(loader.loadRulesContext(edgeDir)).hasSize(6000);

        WorkspaceFileScanner scanner = mock(WorkspaceFileScanner.class);
        Path missingRule = edgeDir.resolve("missing.md");
        when(scanner.findFiles(any(), any(), any(), any()))
            .thenReturn(List.of(RepoPath.of(missingRule, edgeDir)));
        WorkspaceRulesLoader mockScannerLoader = new WorkspaceRulesLoader(
            null, scanner, new SecretRedactionFilter()
        );
        assertThat(mockScannerLoader.loadRulesContext(edgeDir)).isEmpty();
    }

    @Test
    @DisplayName("Given .agents/rules/learned files with proposed, rejected, and ACTIVE status - when loadRulesContext called - then excludes unapproved learned rules")
    void givenLearnedRules_whenLoadRulesContext_thenExcludesProposedAndRejected(@TempDir Path learnedRoot) throws IOException {
        Path learnedDir = Files.createDirectories(learnedRoot.resolve(".agents/rules/learned"));
        Files.writeString(learnedDir.resolve("proposed.md"), """
            ---
            status: proposed
            ---
            # Unapproved Proposed Rule
            """);
        Files.writeString(learnedDir.resolve("rejected.md"), """
            ---
            status: REJECTED
            ---
            # Rejected Rule
            """);
        Files.writeString(learnedDir.resolve("conflicting.md"), """
            ---
            status: proposed
            status: ACTIVE
            ---
            # Conflicting Dual Status Rule
            """);
        Files.writeString(learnedDir.resolve("active.md"), """
            ---
            status: ACTIVE
            ---
            # Approved Active Learned Rule
            """);

        WorkspaceRulesLoader loader = new WorkspaceRulesLoader();
        String loaded = loader.loadRulesContext(learnedRoot);

        assertThat(loaded)
            .contains("Approved Active Learned Rule")
            .doesNotContain("Unapproved Proposed Rule", "Rejected Rule", "Conflicting Dual Status Rule");
    }
}
