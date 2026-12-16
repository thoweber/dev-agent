package guru.thomasweber.devagent.spi.build;

import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Robust Maven build/test output parser and log sanitizer.
 * Drops extraneous downloader and progress bar noise while capturing compilation diagnostics,
 * Surefire assertion failures, runtime exception stack traces, and bootstrap errors.
 */
@ApplicationScoped
@RegisterForReflection
public class MavenOutputParser {

    private static final String LINE_SPLIT_REGEX = "\\r?\\n";

    private static final Pattern DOWNLOAD_PROGRESS = Pattern.compile(
        "^(?:Progress \\(\\d+\\):|Downloading from|Downloaded from|\\[INFO\\] Download(?:ing|ed):).*",
        Pattern.CASE_INSENSITIVE
    );

    private static final Pattern MAVEN_NOISE_ERROR = Pattern.compile(
        "^\\[ERROR\\]\\s*(?:-> \\[Help 1\\]|To see the full stack trace|Re-run Maven using|For more information|\\[Help 1\\]).*"
    );

    private static final Pattern SUREFIRE_SUMMARY_HEADER = Pattern.compile(
        "^\\[ERROR\\]\\s*(?:Failures|Errors):\\s*$"
    );

    private static final Pattern EXCEPTION_HEADER = Pattern.compile(
        "^[a-zA-Z0-9_$.]+(?:Exception|Error|Failure):\\s*.*"
    );

    private static final List<Predicate<String>> MEANINGFUL_ERROR_RULES = List.of(
        trimmed -> trimmed.startsWith("[ERROR]") && !trimmed.equals("[ERROR]") && !trimmed.equals("[ERROR] BUILD FAILURE"),
        trimmed -> trimmed.contains("<<< FAILURE!") || trimmed.contains("<<< ERROR!"),
        trimmed -> trimmed.contains("ERROR [") || trimmed.contains("FATAL ["),
        trimmed -> trimmed.startsWith("Fatal error") || trimmed.startsWith("javac:"),
        trimmed -> EXCEPTION_HEADER.matcher(trimmed).matches()
    );

    private static final List<Predicate<String>> CONTINUATION_RULES = List.of(
        trimmed -> trimmed.startsWith("at ") || trimmed.startsWith("Caused by:") || trimmed.startsWith("Suppressed:"),
        trimmed -> trimmed.startsWith("...") && trimmed.endsWith("more"),
        trimmed -> EXCEPTION_HEADER.matcher(trimmed).matches()
    );

    public SanitizedLog parse(String rawStdout, String rawStderr) {
        return parseInternal(false, 0, rawStdout, rawStderr);
    }

    public SanitizedLog parse(int exitCode, String rawStdout, String rawStderr) {
        return parseInternal(true, exitCode, rawStdout, rawStderr);
    }

    private SanitizedLog parseInternal(boolean hasExplicitExitCode, int explicitExitCode, String rawStdout, String rawStderr) {
        List<String> errorLines = new ArrayList<>();
        String cleanStdout = processStreamIfPresent(rawStdout, errorLines);
        String cleanStderr = processStreamIfPresent(rawStderr, errorLines);

        int effectiveExitCode = resolveEffectiveExitCode(hasExplicitExitCode, explicitExitCode, errorLines);
        if (effectiveExitCode != 0 && errorLines.isEmpty()) {
            recoverOmittedErrors(cleanStdout, cleanStderr, errorLines);
        }

        return SanitizedLog.builder()
            .exitCode(effectiveExitCode)
            .errorCount(errorLines.size())
            .errorLines(Collections.unmodifiableList(errorLines))
            .cleanStdout(cleanStdout)
            .cleanStderr(cleanStderr)
            .build();
    }

    private static String processStreamIfPresent(String rawStream, List<String> errorLines) {
        if (rawStream.isBlank()) {
            return "";
        }
        StringBuilder cleanBuilder = new StringBuilder();
        processLogStream(rawStream, cleanBuilder, errorLines);
        return cleanBuilder.toString().stripTrailing();
    }

    private static int resolveEffectiveExitCode(boolean hasExplicit, int explicit, List<String> errorLines) {
        if (hasExplicit) {
            return explicit;
        }
        if (!errorLines.isEmpty()) {
            return 1;
        }
        return 0;
    }

    private static void processLogStream(String rawStream, StringBuilder cleanBuilder, List<String> errorLines) {
        boolean inErrorBlock = false;
        for (String line : rawStream.split(LINE_SPLIT_REGEX)) {
            if (DOWNLOAD_PROGRESS.matcher(line.trim()).matches()) {
                inErrorBlock = false;
                continue;
            }
            cleanBuilder.append(line).append(System.lineSeparator());
            if (isMeaningfulErrorLine(line)) {
                errorLines.add(line.trim());
                inErrorBlock = true;
            } else if (inErrorBlock && isErrorContinuation(line)) {
                int lastIdx = errorLines.size() - 1;
                errorLines.set(lastIdx, errorLines.get(lastIdx) + "\n" + line.trim());
            } else {
                inErrorBlock = false;
            }
        }
    }

    private static boolean isMeaningfulErrorLine(String line) {
        String trimmed = line.trim();
        if (MAVEN_NOISE_ERROR.matcher(trimmed).matches() || SUREFIRE_SUMMARY_HEADER.matcher(trimmed).matches()) {
            return false;
        }
        if (trimmed.startsWith("[ERROR] Tests run:") && !trimmed.contains("<<< FAILURE!")) {
            return false;
        }
        return MEANINGFUL_ERROR_RULES.stream().anyMatch(rule -> rule.test(trimmed));
    }

    private static boolean isErrorContinuation(String line) {
        if (line.isBlank()) {
            return false;
        }
        String trimmed = line.trim();
        if (trimmed.startsWith("[INFO]") || trimmed.startsWith("[WARNING]") || trimmed.startsWith("[DEBUG]")) {
            return false;
        }
        if (line.startsWith("  ") || line.startsWith("\t")) {
            return true;
        }
        return CONTINUATION_RULES.stream().anyMatch(rule -> rule.test(trimmed));
    }

    private static void recoverOmittedErrors(String cleanStdout, String cleanStderr, List<String> errorLines) {
        if (!cleanStderr.isBlank()) {
            for (String errLine : cleanStderr.split(LINE_SPLIT_REGEX)) {
                String trimmed = errLine.trim();
                if (!trimmed.isBlank()) {
                    errorLines.add(trimmed);
                }
            }
            return;
        }
        if (!cleanStdout.isBlank()) {
            recoverFromStdout(cleanStdout, errorLines);
        }
    }

    private static void recoverFromStdout(String cleanStdout, List<String> errorLines) {
        String[] stdoutLines = cleanStdout.split(LINE_SPLIT_REGEX);
        for (String outLine : stdoutLines) {
            String trimmed = outLine.trim();
            if (isRecoverableStdoutLine(trimmed)) {
                errorLines.add(trimmed);
            }
        }
        if (errorLines.isEmpty() && stdoutLines.length > 0) {
            errorLines.add(stdoutLines[stdoutLines.length - 1].trim());
        }
    }

    private static boolean isRecoverableStdoutLine(String trimmed) {
        String lower = trimmed.toLowerCase(Locale.ROOT);
        return trimmed.contains("OutOfMemoryError")
            || trimmed.contains("BUILD FAILURE")
            || lower.contains("fatal")
            || lower.contains("error");
    }
}
