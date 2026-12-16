package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.spi.build.SanitizedLog;
import guru.thomasweber.devagent.workspace.BackendBuildService;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;


/**
 * Strips ANSI formatting and CI timestamps, delegates error parsing to the active
 * {@link BackendBuildService} SPI (ADR-002), and enforces {@link SecretRedactionFilter}
 * credential quarantine on remote job logs (ADR-008).
 */
@ApplicationScoped
@RegisterForReflection
public class RemoteLogSanitizer {

    public static final int MAX_PROMPT_CHARS = 8000;

    private static final String RAW_LOG_REQUIRED = "rawLog must not be null";
    private static final Pattern ANSI_PATTERN = Pattern.compile("\\u001B\\[[0-9;]*[A-Za-z]");
    private static final Pattern ACTIONS_TIMESTAMP = Pattern.compile("(?m)^\\d{4}-\\d{2}-\\d{2}T[\\d:.]+Z\\s?");

    private final BackendBuildService backendBuildService;
    private final SecretRedactionFilter secretFilter;

    @Inject
    public RemoteLogSanitizer(BackendBuildService backendBuildService, SecretRedactionFilter secretFilter) {
        this.backendBuildService = Objects.requireNonNullElseGet(
            backendBuildService,
            () -> new BackendBuildService(new WorkspaceContextResolver(), new SubprocessExecutor())
        );
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public RemoteLogSanitizer() {
        this(
            new BackendBuildService(new WorkspaceContextResolver(), new SubprocessExecutor()),
            new SecretRedactionFilter()
        );
    }

    public SanitizedLog sanitizeFailureLog(String rawLog) {
        Objects.requireNonNull(rawLog, RAW_LOG_REQUIRED);
        if (rawLog.isBlank()) {
            return SanitizedLog.builder().exitCode(1).errorCount(0).errorLines(List.of()).build();
        }
        return backendBuildService.sanitizeBuildLog(1, scrubRawLog(rawLog), "");
    }

    public SanitizedLog sanitizeFailureLog(Path projectRoot, String rawLog) {
        Objects.requireNonNull(rawLog, RAW_LOG_REQUIRED);
        if (rawLog.isBlank()) {
            return SanitizedLog.builder().exitCode(1).errorCount(0).errorLines(List.of()).build();
        }
        return backendBuildService.sanitizeBuildLog(projectRoot, 1, scrubRawLog(rawLog), "");
    }

    private String scrubRawLog(String rawLog) {
        String withoutAnsi = ANSI_PATTERN.matcher(rawLog).replaceAll("");
        String withoutTimestamps = ACTIONS_TIMESTAMP.matcher(withoutAnsi).replaceAll("");
        return secretFilter.sanitize(withoutTimestamps).value();
    }

    public String formatForPrompt(String rawLog) {
        Objects.requireNonNull(rawLog, "rawLog must not be null");
        if (rawLog.isBlank()) {
            return "";
        }
        return formatParsedForPrompt(sanitizeFailureLog(rawLog));
    }

    public String formatForPrompt(Path projectRoot, String rawLog) {
        Objects.requireNonNull(rawLog, "rawLog must not be null");
        if (rawLog.isBlank()) {
            return "";
        }
        return formatParsedForPrompt(sanitizeFailureLog(projectRoot, rawLog));
    }

    private String formatParsedForPrompt(SanitizedLog parsed) {
        String body;
        if (!parsed.errorLines().isEmpty()) {
            body = String.join("\n", parsed.errorLines());
        } else {
            body = parsed.cleanStdout();
        }
        String scrubbed = secretFilter.sanitize(body).value();
        if (scrubbed.length() <= MAX_PROMPT_CHARS) {
            return scrubbed;
        }
        int start = scrubbed.length() - MAX_PROMPT_CHARS;
        return "... [truncated]\n" + scrubbed.substring(start);
    }
}
