package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.DoctorCheckResult;
import guru.thomasweber.devagent.testutil.ProcessResultMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ToolchainDoctorServiceTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given git, java, mvnw, and bwrap all available - when checking toolchain - then returns OK for every probe")
    void testAllToolsAvailable() throws IOException {
        Files.writeString(tempDir.resolve("mvnw"), "#!/bin/sh\n");
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "--version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("git version 2.47.0\n"));
        when(executor.execute(eq(List.of("java", "-version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResult.builder()
                .exitCode(0)
                .stdOut("")
                .stdErr("openjdk version \"25\"\n")
                .timedOut(false)
                .truncated(false)
                .build());
        when(executor.execute(eq(List.of(tempDir.resolve("mvnw").toAbsolutePath().toString(), "--version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("Apache Maven 3.9.9\n"));
        when(executor.execute(eq(List.of("bwrap", "--version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("bubblewrap 0.11.0\n"));

        ToolchainDoctorService service = new ToolchainDoctorService(executor);
        List<DoctorCheckResult> results = service.checkToolchain(tempDir);

        assertThat(results).hasSize(4);
        assertThat(results).allMatch(r -> r.status() == DoctorCheckResult.CheckStatus.OK);
        assertThat(results.get(0).detail()).isEqualTo("git version 2.47.0");
        assertThat(results.get(1).detail()).isEqualTo("openjdk version \"25\"");
    }

    @Test
    @DisplayName("Given missing git and missing optional bwrap - when checking toolchain - then marks git FAIL and bwrap WARN")
    void testMissingRequiredAndOptionalTools() {
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "--version")), eq(tempDir), any(Duration.class)))
            .thenThrow(new WorkspaceException("not found"));
        when(executor.execute(eq(List.of("java", "-version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success(""));
        when(executor.execute(eq(List.of("mvn", "--version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("Apache Maven 3.10.3"));
        when(executor.execute(eq(List.of("bwrap", "--version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.failure(127, "", "not found"));

        ToolchainDoctorService service = new ToolchainDoctorService(executor);
        List<DoctorCheckResult> results = service.checkToolchain(tempDir);

        assertThat(results.get(0).status()).isEqualTo(DoctorCheckResult.CheckStatus.FAIL);
        assertThat(results.get(1).status()).isEqualTo(DoctorCheckResult.CheckStatus.OK);
        assertThat(results.get(1).detail()).isEqualTo("available");
        assertThat(results.get(2).status()).isEqualTo(DoctorCheckResult.CheckStatus.OK);
        assertThat(results.get(3).status()).isEqualTo(DoctorCheckResult.CheckStatus.WARN);
    }

    @Test
    @DisplayName("Given symlink mvnw and single-line version output - when checking toolchain - then falls back to mvn and trims cleanly")
    void testSymlinkMvnwFallsBackToMvn() throws IOException {
        Path realFile = Files.writeString(tempDir.resolve("real-mvn"), "#!/bin/sh\n");
        Files.createSymbolicLink(tempDir.resolve("mvnw"), realFile);
        SubprocessExecutor executor = mock(SubprocessExecutor.class);
        when(executor.execute(eq(List.of("git", "--version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("git version 2.47.0"));
        when(executor.execute(eq(List.of("java", "-version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("openjdk 25"));
        when(executor.execute(eq(List.of("mvn", "--version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("Apache Maven 3.10.3"));
        when(executor.execute(eq(List.of("bwrap", "--version")), eq(tempDir), any(Duration.class)))
            .thenReturn(ProcessResultMother.success("bubblewrap 0.11.0"));

        ToolchainDoctorService service = new ToolchainDoctorService(executor);
        List<DoctorCheckResult> results = service.checkToolchain(tempDir);

        assertThat(results.get(2).status()).isEqualTo(DoctorCheckResult.CheckStatus.OK);
        assertThat(results.get(2).detail()).isEqualTo("Apache Maven 3.10.3");
    }
}
