package guru.thomasweber.devagent.spi.build;

import org.jspecify.annotations.Nullable;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.isNull;

/**
 * Parses unified Git diffs into per-{@code pom.xml} added-line chunks and changed new-line sets.
 */
final class PomUnifiedDiffParser {

    private static final Pattern HUNK_HEADER_PATTERN = Pattern.compile("^@@\\s+-\\d+(?:,\\d+)?\\s+\\+(\\d+)(?:,(\\d+))?\\s+@@.*$");

    private PomUnifiedDiffParser() {}

    record PomDiffChunk(StringBuilder addedLines, Set<Integer> changedNewLines) {
        PomDiffChunk() {
            this(new StringBuilder(), new HashSet<>());
        }
    }

    static Map<String, PomDiffChunk> collectPomDiffChunks(String unifiedDiff) {
        Map<String, PomDiffChunk> chunks = new LinkedHashMap<>();
        DiffScanState state = new DiffScanState(chunks);
        for (String line : unifiedDiff.lines().toList()) {
            processDiffLine(state, line);
        }
        return chunks;
    }

    private static void processDiffLine(DiffScanState state, String line) {
        if (line.startsWith("diff --git ")) {
            state.resetChunk();
            return;
        }
        Optional<String> targetPath = extractDiffTargetPath(line);
        if (targetPath.isPresent()) {
            state.selectTargetPath(targetPath.get());
            return;
        }
        if (isNull(state.current)) {
            return;
        }
        Matcher hunkMatcher = HUNK_HEADER_PATTERN.matcher(line);
        if (hunkMatcher.matches()) {
            state.currentNewLine = Integer.parseInt(hunkMatcher.group(1));
        } else if (line.startsWith("+") && !line.startsWith("+++")) {
            state.recordAddedLine(line.substring(1));
        } else if (line.startsWith(" ") && state.currentNewLine > 0) {
            state.currentNewLine++;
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

    private static final class DiffScanState {
        private final Map<String, PomDiffChunk> chunks;
        private @Nullable PomDiffChunk current;
        private int currentNewLine = -1;

        private DiffScanState(Map<String, PomDiffChunk> chunks) {
            this.chunks = chunks;
        }

        private void resetChunk() {
            this.current = null;
            this.currentNewLine = -1;
        }

        private void selectTargetPath(String path) {
            boolean safeRel = !path.startsWith("/") && !path.contains("..");
            if (safeRel && (path.equals(MavenBuildSystem.POM_XML) || path.endsWith("/" + MavenBuildSystem.POM_XML))) {
                this.current = chunks.computeIfAbsent(path, _ -> new PomDiffChunk());
            } else {
                this.current = null;
            }
            this.currentNewLine = -1;
        }

        private void recordAddedLine(String content) {
            PomDiffChunk chunk = Objects.requireNonNull(current, "current diff chunk must be selected");
            chunk.addedLines().append(content).append('\n');
            if (currentNewLine > 0) {
                chunk.changedNewLines().add(currentNewLine);
                currentNewLine++;
            }
        }
    }
}
