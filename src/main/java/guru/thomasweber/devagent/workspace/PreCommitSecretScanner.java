package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.model.SecretScanFinding;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/**
 * In-process, zero-binary pre-commit diff scanner combining curated credential regex signatures
 * with Shannon entropy checks (ADR-018). Never exposes matched secret values in findings.
 */
@ApplicationScoped
@RegisterForReflection
public class PreCommitSecretScanner {

    private static final double MIN_HIGH_ENTROPY_BITS = 4.5;
    private static final int MIN_ENTROPY_TOKEN_LENGTH = 20;
    private static final Pattern HUNK_HEADER = Pattern.compile("^@@\\s+-\\d+(?:,\\d+)?\\s+\\+(\\d+)(?:,\\d+)?\\s+@@.*$");
    private static final Pattern TOKEN_CANDIDATE = Pattern.compile("[A-Za-z0-9_+/=-]{20,256}");
    private static final Pattern UUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern HEX_DIGEST_PATTERN = Pattern.compile("^[0-9a-fA-F]{32,128}$");

    private final SecretRedactionFilter secretFilter;

    @Inject
    public PreCommitSecretScanner(SecretRedactionFilter secretFilter) {
        this.secretFilter = Objects.requireNonNullElseGet(secretFilter, SecretRedactionFilter::new);
    }

    public PreCommitSecretScanner() {
        this(new SecretRedactionFilter());
    }

    public List<SecretScanFinding> scanDiff(String unifiedDiff) {
        Objects.requireNonNull(unifiedDiff, "unifiedDiff must not be null");
        if (unifiedDiff.isBlank()) {
            return List.of();
        }
        List<SecretScanFinding> findings = new ArrayList<>();
        String currentFile = "<unknown>";
        int currentLine = 0;

        for (String line : unifiedDiff.lines().toList()) {
            Optional<String> targetFile = extractDiffTargetPath(line);
            if (line.startsWith("diff --git ")) {
                currentLine = 0;
            } else if (targetFile.isPresent()) {
                currentFile = targetFile.get();
            } else {
                currentLine = scanDiffLine(line, currentFile, currentLine, findings);
            }
        }
        return List.copyOf(findings);
    }

    private int scanDiffLine(String line, String currentFile, int currentLine, List<SecretScanFinding> findings) {
        Matcher hunkMatcher = HUNK_HEADER.matcher(line);
        if (hunkMatcher.matches()) {
            return Integer.parseInt(hunkMatcher.group(1));
        }
        if (line.startsWith(" ") && currentLine > 0) {
            return currentLine + 1;
        }
        if (!line.startsWith("+") || line.startsWith("+++")) {
            return currentLine;
        }
        String added = line.substring(1);
        int lineNum = Math.max(1, currentLine);
        scanAddedLine(currentFile, added, lineNum, findings);
        return currentLine + 1;
    }

    private void scanAddedLine(String currentFile, String added, int lineNum, List<SecretScanFinding> findings) {
        Optional<String> curatedCategory = secretFilter.detectSecretMatchCategory(added);
        if (curatedCategory.isPresent()) {
            findings.add(SecretScanFinding.builder()
                .filePath(currentFile)
                .lineNumber(lineNum)
                .ruleName(curatedCategory.get())
                .redactionNotice("Curated credential pattern detected (" + curatedCategory.get() + "); value withheld")
                .build());
            return;
        }
        if (containsHighEntropyToken(added)) {
            findings.add(SecretScanFinding.builder()
                .filePath(currentFile)
                .lineNumber(lineNum)
                .ruleName("HIGH_ENTROPY_TOKEN")
                .redactionNotice("High-entropy token detected; value withheld")
                .build());
        }
    }

    private static Optional<String> extractDiffTargetPath(String line) {
        if (!line.startsWith("+++") || line.length() < 5 || !Character.isWhitespace(line.charAt(3))) {
            return Optional.empty();
        }
        String candidate = line.substring(4).trim();
        if (candidate.startsWith("b/")) {
            candidate = candidate.substring(2);
        }
        if (candidate.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(candidate);
    }

    private static boolean containsHighEntropyToken(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("package ") || trimmed.startsWith("import ")) {
            return false;
        }
        Matcher matcher = TOKEN_CANDIDATE.matcher(line);
        while (matcher.find()) {
            String candidate = matcher.group();
            if (isExemptToken(candidate)) {
                continue;
            }
            if (shannonEntropy(candidate) >= MIN_HIGH_ENTROPY_BITS) {
                return true;
            }
        }
        return false;
    }

    private static boolean isExemptToken(String token) {
        if (token.length() < MIN_ENTROPY_TOKEN_LENGTH) {
            return true;
        }
        if (UUID_PATTERN.matcher(token).matches() || HEX_DIGEST_PATTERN.matcher(token).matches()) {
            return true;
        }
        return !containsMixedCharacterClasses(token);
    }

    private static boolean containsMixedCharacterClasses(String token) {
        boolean hasLower = false;
        boolean hasUpper = false;
        boolean hasDigit = false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (Character.isLowerCase(c)) {
                hasLower = true;
            } else if (Character.isUpperCase(c)) {
                hasUpper = true;
            } else if (Character.isDigit(c)) {
                hasDigit = true;
            }
        }
        return hasLower && hasUpper && hasDigit;
    }

    static double shannonEntropy(String input) {
        Objects.requireNonNull(input, "input must not be null");
        if (input.isEmpty()) {
            return 0.0;
        }
        Map<Character, Integer> counts = new HashMap<>();
        for (int i = 0; i < input.length(); i++) {
            counts.merge(input.charAt(i), 1, Integer::sum);
        }
        double entropy = 0.0;
        double len = input.length();
        for (int count : counts.values()) {
            double p = count / len;
            entropy -= p * (Math.log(p) / Math.log(2.0));
        }
        return entropy;
    }
}
