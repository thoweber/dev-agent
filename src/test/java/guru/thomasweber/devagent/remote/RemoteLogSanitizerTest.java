package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class RemoteLogSanitizerTest {

    @TempDir
    Path tempDir;

    private final RemoteLogSanitizer sanitizer = new RemoteLogSanitizer(
        new BackendBuildService(new WorkspaceContextResolver(), new SubprocessExecutor()),
        new SecretRedactionFilter()
    );

    @Test
    @DisplayName("Given raw GitHub Actions Maven log with ANSI codes, timestamps, and credentials - when sanitized - then isolates errors and redacts secrets")
    void givenRawActionsLog_whenSanitized_thenIsolatesErrorsAndRedactsSecrets() throws IOException {
        Files.writeString(tempDir.resolve("pom.xml"), "<project/>");
        String raw = """
            2026-12-03T18:00:01.1234567Z \u001B[36mDownloading from central: https://repo.maven.apache.org/foo.jar\u001B[0m
            2026-12-03T18:00:02.0000000Z [ERROR] COMPILATION ERROR :
            2026-12-03T18:00:02.1111111Z [ERROR] /home/runner/work/src/Main.java:[10,5] cannot find symbol
            2026-12-03T18:00:02.2222222Z Authorization: Bearer ghp_1234567890abcdefghijklmnopqrstuvwxyz1234
            """;

        SanitizedLog log = sanitizer.sanitizeFailureLog(tempDir, raw);

        assertThat(log.hasErrors()).isTrue();
        assertThat(log.cleanStdout()).doesNotContain("\u001B[", "2026-12-03T18:00:01");
        assertThat(log.cleanStdout()).doesNotContain("ghp_1234567890");
        assertThat(log.errorLines()).anySatisfy(line -> assertThat(line).contains("cannot find symbol"));
        assertThat(sanitizer.formatForPrompt(tempDir, raw))
            .contains("cannot find symbol")
            .doesNotContain("ghp_1234567890");
    }

    @Test
    @DisplayName("Given oversized non-error build log - when formatted for prompt - then retains trailing failure diagnostics and redacts secrets")
    void givenOversizedLogWithoutErrorPrefix_whenFormatted_thenRetainsTailAndRedacts() {
        String headerNoise = "HEAD_ONLY_MARKER " + "X ".repeat(4500);
        String tailFailure = "\nFATAL_TAIL_ERROR token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234";

        String promptSummary = sanitizer.formatForPrompt(headerNoise + tailFailure);

        assertThat(promptSummary)
            .startsWith("... [truncated]\n")
            .hasSizeLessThanOrEqualTo(RemoteLogSanitizer.MAX_PROMPT_CHARS + 32)
            .contains("FATAL_TAIL_ERROR")
            .doesNotContain("ghp_1234567890", "HEAD_ONLY_MARKER");
    }

    @Test
    @DisplayName("Given null or blank log - when formatted or sanitized - then returns empty safely")
    void givenNullOrBlankLog_whenFormatted_thenReturnsEmpty() {
        assertThat(sanitizer.formatForPrompt(null)).isEmpty();
        assertThat(sanitizer.formatForPrompt("   ")).isEmpty();
        assertThat(sanitizer.formatForPrompt(tempDir, null)).isEmpty();
        assertThat(sanitizer.formatForPrompt(tempDir, "   ")).isEmpty();
        assertThat(sanitizer.sanitizeFailureLog(null).errorLines()).isEmpty();
        assertThat(sanitizer.sanitizeFailureLog("   ").errorLines()).isEmpty();
        assertThat(sanitizer.sanitizeFailureLog(tempDir, null).errorLines()).isEmpty();
        assertThat(sanitizer.sanitizeFailureLog(tempDir, "   ").errorLines()).isEmpty();
        assertThat(new RemoteLogSanitizer(null, null).formatForPrompt("Plain stdout line without error prefix"))
            .isEqualTo("Plain stdout line without error prefix");
    }
}
