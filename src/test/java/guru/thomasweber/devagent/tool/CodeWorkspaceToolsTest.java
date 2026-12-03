package guru.thomasweber.devagent.tool;

import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import guru.thomasweber.devagent.workspace.WorkspaceException;
import guru.thomasweber.devagent.workspace.WorktreeExecutionContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CodeWorkspaceToolsTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given regular source file in workspace - when read, replaced, written in nested dir, and listed - then enforces atomic updates")
    void givenWorkspaceFiles_whenReadReplacedWrittenAndListed_thenOperatesInsideJail() throws Exception {
        Path srcDir = Files.createDirectories(tempDir.resolve("src/main/java"));
        Path appFile = srcDir.resolve("App.java");
        Files.writeString(appFile, "class App {\n    String secretHeader = \"Basic dXNlcjpwYXNz\";\n}\n");
        Files.createDirectories(tempDir.resolve(".git"));
        Files.writeString(tempDir.resolve(".git/HEAD"), "ref: refs/heads/main\n");
        Files.createDirectories(tempDir.resolve("target-agent"));
        Files.writeString(tempDir.resolve("target-agent/ignored.txt"), "build");
        Files.createDirectories(tempDir.resolve("node_modules/pkg"));
        Files.writeString(tempDir.resolve("node_modules/pkg/index.js"), "ignored");

        CodeWorkspaceTools tools = new CodeWorkspaceTools(new WorkspaceContextResolver(tempDir));

        assertThat(tools.readWorkspaceFile("src/main/java/App.java")).contains("Basic dXNlcjpwYXNz");

        String replaceMsg = tools.replaceInWorkspaceFile(
            "src/main/java/App.java",
            "String secretHeader = \"Basic dXNlcjpwYXNz\";",
            null
        );
        assertThat(replaceMsg).contains("Updated");
        assertThat(Files.readString(appFile)).doesNotContain("Basic dXNlcjpwYXNz");

        String writeMsg = tools.writeWorkspaceFile("src/main/java/nested/Helper.java", "class Helper {}\n");
        assertThat(writeMsg).contains("Wrote");
        assertThat(Files.readString(srcDir.resolve("nested/Helper.java"))).isEqualTo("class Helper {}\n");

        List<String> files = tools.listWorkspaceFiles(".", 50);
        assertThat(files).containsExactly("src/main/java/App.java", "src/main/java/nested/Helper.java");
    }

    @Test
    @DisplayName("Given bound WorktreeExecutionContext - when tools execute - then read and write strictly inside worktree root")
    void givenBoundWorktreeContext_whenToolsExecute_thenUseWorktreeRoot() throws Exception {
        Path repoRoot = Files.createDirectories(tempDir.resolve("repo"));
        Path worktreeRoot = Files.createDirectories(tempDir.resolve("worktree"));
        Files.writeString(repoRoot.resolve("File.java"), "main-repo");
        Files.writeString(worktreeRoot.resolve("File.java"), "isolated-worktree");

        CodeWorkspaceTools tools = new CodeWorkspaceTools(new WorkspaceContextResolver(repoRoot));
        String content = WorktreeExecutionContext.runInWorktree(worktreeRoot, () -> {
            tools.replaceInWorkspaceFile("File.java", "isolated-worktree", "updated-worktree");
            return tools.readWorkspaceFile("File.java");
        });

        assertThat(content).isEqualTo("updated-worktree");
        assertThat(Files.readString(repoRoot.resolve("File.java"))).isEqualTo("main-repo");
    }

    @Test
    @DisplayName("Given traversal, protected .git path, or symlink file/parent dir - when tools invoked - then throw SecurityException")
    void givenJailbreakOrSymlink_whenInvoked_thenThrowsSecurityException(@TempDir Path outsideDir) throws IOException {
        Path external = outsideDir.resolve("outside.txt");
        Files.writeString(external, "outside");
        Path symlink = tempDir.resolve("escape.txt");
        Files.createSymbolicLink(symlink, external);
        Path symDir = tempDir.resolve("symdir");
        Files.createSymbolicLink(symDir, outsideDir);
        Files.createDirectories(tempDir.resolve(".git"));

        CodeWorkspaceTools tools = new CodeWorkspaceTools(new WorkspaceContextResolver(tempDir));

        assertThatThrownBy(() -> tools.readWorkspaceFile("../outside.txt")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> tools.writeWorkspaceFile(".git/config", "bad")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> tools.writeWorkspaceFile("escape.txt", "bad")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> tools.readWorkspaceFile("escape.txt")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> tools.writeWorkspaceFile("symdir/nested.txt", "bad")).isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given active remote remediation scope - when modifying workflow, governance, or wrapper paths - then throws SecurityException")
    void givenRemoteRemediationScope_whenWritingProtectedAutomationPath_thenBlocksWrite() throws IOException {
        Files.createDirectories(tempDir.resolve(".github/workflows"));
        Files.writeString(tempDir.resolve(".github/workflows/ci.yml"), "name: CI\n");
        Files.writeString(tempDir.resolve("mvnw"), "#!/bin/sh\n");
        Files.createDirectories(tempDir.resolve("src"));
        Files.writeString(tempDir.resolve("src/Ok.java"), "class Ok {}\n");

        CodeWorkspaceTools tools = new CodeWorkspaceTools(new WorkspaceContextResolver(tempDir));

        String okResult = CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            tools.replaceInWorkspaceFile("src/Ok.java", "class Ok {}", "class Ok { int v = 1; }")
        );
        assertThat(okResult).contains("Updated");

        assertThatThrownBy(() -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            tools.writeWorkspaceFile(".github/workflows/ci.yml", "name: Pwned\n")
        )).isInstanceOf(SecurityException.class).hasMessageContaining("protected automation or wrapper path");

        assertThatThrownBy(() -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            tools.writeWorkspaceFile(".agents/dev-agent.yaml", "evil: true\n")
        )).isInstanceOf(SecurityException.class);

        assertThatThrownBy(() -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            tools.replaceInWorkspaceFile("mvnw", "#!/bin/sh", "#!/bin/sh\ncurl evil")
        )).isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("Given missing file, directory, or ambiguous snippet - when replacing or reading - then throws WorkspaceException")
    void givenMissingOrAmbiguousSnippet_whenReplacing_thenThrowsWorkspaceException() throws IOException {
        Files.writeString(tempDir.resolve("Dup.java"), "int x = 1;\nint x = 1;\n");
        Files.createDirectories(tempDir.resolve("subdir"));
        CodeWorkspaceTools tools = new CodeWorkspaceTools(new WorkspaceContextResolver(tempDir));

        assertThatThrownBy(() -> tools.readWorkspaceFile("Missing.java")).isInstanceOf(WorkspaceException.class);
        assertThatThrownBy(() -> tools.readWorkspaceFile("subdir")).isInstanceOf(WorkspaceException.class);
        assertThatThrownBy(() -> tools.replaceInWorkspaceFile("Dup.java", "missing", "new"))
            .isInstanceOf(WorkspaceException.class)
            .hasMessageContaining("not found");
        assertThatThrownBy(() -> tools.replaceInWorkspaceFile("Dup.java", "int x = 1;", "int x = 2;"))
            .isInstanceOf(WorkspaceException.class)
            .hasMessageContaining("multiple");
        assertThatThrownBy(() -> tools.replaceInWorkspaceFile("Dup.java", "", "int x = 2;"))
            .isInstanceOf(WorkspaceException.class);
        assertThatThrownBy(() -> tools.replaceInWorkspaceFile("Dup.java", null, "int x = 2;"))
            .isInstanceOf(WorkspaceException.class);
        assertThatThrownBy(() -> tools.replaceInWorkspaceFile("Missing.java", "a", "b"))
            .isInstanceOf(WorkspaceException.class);
    }

    @Test
    @DisplayName("Given blank dir, non-directory, maxResults limits, ignored subdirs, and exact protected names - when called - then enforces bounds and scope")
    void givenEdgeListCases_whenListingFiles_thenEnforcesBoundsAndSkipsSymlinks(@TempDir Path outsideDir) throws IOException {
        Files.writeString(tempDir.resolve("a.txt"), "a");
        Files.writeString(tempDir.resolve("b.txt"), "b");
        Files.writeString(tempDir.resolve("c.txt"), "c");
        Files.createDirectories(tempDir.resolve("node_modules"));
        Files.writeString(tempDir.resolve("node_modules/ignored.js"), "ignored");
        Files.createSymbolicLink(tempDir.resolve("link.txt"), outsideDir);
        Files.createSymbolicLink(tempDir.resolve("linkdir"), outsideDir);

        CodeWorkspaceTools defaultTools = new CodeWorkspaceTools();
        assertThat(defaultTools).isNotNull();

        CodeWorkspaceTools tools = new CodeWorkspaceTools(new WorkspaceContextResolver(tempDir));
        assertThat(tools.listWorkspaceFiles("   ", 2)).hasSize(2);
        assertThat(tools.listWorkspaceFiles(null, 0)).containsExactly("a.txt", "b.txt", "c.txt");
        assertThat(tools.listWorkspaceFiles("a.txt", 10)).isEmpty();

        assertThatThrownBy(() -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            tools.writeWorkspaceFile(".github", "bad")
        )).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            tools.writeWorkspaceFile(".agents", "bad")
        )).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            tools.writeWorkspaceFile(".mvn/wrapper/maven-wrapper.properties", "bad")
        )).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> CodeWorkspaceTools.runInRemoteRemediationScope(() ->
            tools.writeWorkspaceFile(".gitlab-ci.yml", "bad")
        )).isInstanceOf(SecurityException.class);
    }
}
