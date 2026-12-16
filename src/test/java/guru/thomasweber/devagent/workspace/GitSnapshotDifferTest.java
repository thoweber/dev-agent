package guru.thomasweber.devagent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GitSnapshotDifferTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given clean working tree - when createCandidateSnapshot - then returns HEAD without creating snapshot commit")
    void givenCleanTree_whenCreateCandidateSnapshot_thenReturnsHead() {
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "rev-parse", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(okResult("abc123\n"));
        when(executor.execute(eq(List.of("git", "status", "--porcelain")), eq(tempDir), any(Duration.class)))
            .thenReturn(okResult(""));

        GitSnapshotDiffer differ = new GitSnapshotDiffer(executor);
        assertThat(differ.createCandidateSnapshot(tempDir)).isEqualTo("abc123");
    }

    @Test
    @DisplayName("Given dirty working tree - when createCandidateSnapshot - then builds ephemeral commit-tree snapshot")
    void givenDirtyTree_whenCreateCandidateSnapshot_thenBuildsSnapshotCommit() {
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "rev-parse", "HEAD")), eq(tempDir), any(Duration.class)))
            .thenReturn(okResult("head111\n"));
        when(executor.execute(eq(List.of("git", "status", "--porcelain")), eq(tempDir), any(Duration.class)))
            .thenReturn(okResult(" M Foo.java\n"));
        when(executor.execute(eq(List.of("git", "rev-parse", "--git-dir")), eq(tempDir), any(Duration.class)))
            .thenReturn(okResult(".git\n"));
        when(executor.execute(eq(List.of("git", "read-tree", "head111")), eq(tempDir), any(Duration.class), anyMap()))
            .thenReturn(okResult(""));
        when(executor.execute(eq(List.of("git", "add", "-A")), eq(tempDir), any(Duration.class), anyMap()))
            .thenReturn(okResult(""));
        when(executor.execute(eq(List.of("git", "write-tree")), eq(tempDir), any(Duration.class), anyMap()))
            .thenReturn(okResult("tree222\n"));
        when(executor.execute(
            eq(List.of("git", "commit-tree", "tree222", "-p", "head111", "-m", "dev-agent candidate snapshot")),
            eq(tempDir),
            any(Duration.class),
            anyMap()
        )).thenReturn(okResult("snap333\n"));

        GitSnapshotDiffer differ = new GitSnapshotDiffer(executor);
        assertThat(differ.createCandidateSnapshot(tempDir)).isEqualTo("snap333");
    }

    @Test
    @DisplayName("Given unsafe commit ref - when computeDiffBetween - then throws SecurityException")
    void givenUnsafeRef_whenComputeDiffBetween_thenThrowsSecurityException() {
        GitSnapshotDiffer differ = new GitSnapshotDiffer(mock(SubprocessExecutor.class));
        assertThatThrownBy(() -> differ.computeDiffBetween(tempDir, "--upload-pack=evil", "HEAD"))
            .isInstanceOf(SecurityException.class);
    }

    private static ProcessResult okResult(String stdOut) {
        return ProcessResult.builder()
            .exitCode(0)
            .stdOut(stdOut)
            .stdErr("")
            .build();
    }
}
