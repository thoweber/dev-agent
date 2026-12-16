package guru.thomasweber.devagent.spi.build;

import guru.thomasweber.devagent.model.DependencyCoordinate;
import guru.thomasweber.devagent.workspace.PathGuard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.isNull;

/**
 * Extracts added or updated Maven dependency coordinates from {@code pom.xml} unified diffs
 * for OSV.dev pre-commit auditing (ADR-018).
 */
final class MavenPomDependencyExtractor {

    private static final String MAVEN_ECOSYSTEM = "Maven";
    private static final Pattern HUNK_HEADER_PATTERN = Pattern.compile("^@@\\s+-\\d+(?:,\\d+)?\\s+\\+(\\d+)(?:,(\\d+))?\\s+@@.*$");
    private static final Pattern DEPENDENCY_BLOCK_PATTERN = Pattern.compile("(?s)<dependency>(.*?)</dependency>");
    private static final Pattern GROUP_ID_PATTERN = Pattern.compile("<groupId>([^<]+)</groupId>");
    private static final Pattern ARTIFACT_ID_PATTERN = Pattern.compile("<artifactId>([^<]+)</artifactId>");
    private static final Pattern VERSION_PATTERN = Pattern.compile("<version>([^<]+)</version>");
    private static final Pattern PROPERTY_REF_PATTERN = Pattern.compile("^\\$\\{([^}]+)}$");
    private static final Pattern XML_PROP_ENTRY_PATTERN = Pattern.compile("<([a-zA-Z0-9_.-]+)>([^<]+)</\\1>");
    private static final Pattern PROPERTIES_BLOCK_PATTERN = Pattern.compile("(?s)<properties>(.*?)</properties>");

    private MavenPomDependencyExtractor() {
    }

    static List<DependencyCoordinate> extractChangedDependencies(String unifiedDiff, Path projectRoot) {
        if (isNull(unifiedDiff) || unifiedDiff.isBlank()) {
            return List.of();
        }
        Map<String, PomDiffChunk> pomChunks = collectPomDiffChunks(unifiedDiff);
        if (pomChunks.isEmpty()) {
            return List.of();
        }

        Map<String, String> rootProperties = resolveSafePom(projectRoot, MavenBuildSystem.POM_XML)
            .map(MavenPomDependencyExtractor::loadPomProperties)
            .orElseGet(Map::of);
        Set<DependencyCoordinate> results = new LinkedHashSet<>();

        for (Map.Entry<String, PomDiffChunk> entry : pomChunks.entrySet()) {
            String pomRelPath = entry.getKey();
            PomDiffChunk chunk = entry.getValue();
            if (chunk.addedLines().isEmpty() && chunk.changedNewLines().isEmpty()) {
                continue;
            }

            Optional<Path> pomFile = resolveSafePom(projectRoot, pomRelPath);
            Optional<String> postDiffPomXml = pomFile.flatMap(MavenPomDependencyExtractor::readPomSafely);
            Map<String, String> effectiveProps = new HashMap<>(rootProperties);
            if (postDiffPomXml.isPresent()) {
                effectiveProps.putAll(extractPropertiesFromXml(postDiffPomXml.get()));
                extractFromPostDiffPom(postDiffPomXml.get(), chunk.changedNewLines(), effectiveProps, results);
            }
            extractFromAddedLines(chunk.addedLines().toString(), effectiveProps, results);
        }
        return new ArrayList<>(results);
    }

    private static void extractFromAddedLines(
        String addedLines,
        Map<String, String> properties,
        Set<DependencyCoordinate> results
    ) {
        if (addedLines.isBlank()) {
            return;
        }
        Matcher depMatcher = DEPENDENCY_BLOCK_PATTERN.matcher(addedLines);
        while (depMatcher.find()) {
            addCoordinateIfValid(depMatcher.group(1), properties, results);
        }
    }

    private static void extractFromPostDiffPom(
        String pomXml,
        Set<Integer> changedNewLines,
        Map<String, String> properties,
        Set<DependencyCoordinate> results
    ) {
        if (changedNewLines.isEmpty()) {
            return;
        }
        Set<String> changedProperties = findChangedPropertyNames(pomXml, changedNewLines);
        Matcher depMatcher = DEPENDENCY_BLOCK_PATTERN.matcher(pomXml);
        while (depMatcher.find()) {
            int startLine = lineNumberAtOffset(pomXml, depMatcher.start());
            int endLine = lineNumberAtOffset(pomXml, depMatcher.end());
            String block = depMatcher.group(1);

            boolean lineOverlaps = overlapsChangedLine(startLine, endLine, changedNewLines);
            Optional<String> rawVersion = extractTag(VERSION_PATTERN, block);
            boolean propertyChanged = rawVersion.isPresent() && isReferencingChangedProperty(rawVersion.get(), changedProperties);
            if (lineOverlaps || propertyChanged) {
                addCoordinateIfValid(block, properties, results);
            }
        }
    }

    private static Set<String> findChangedPropertyNames(String pomXml, Set<Integer> changedNewLines) {
        Set<String> changed = new HashSet<>();
        Matcher propsMatcher = PROPERTIES_BLOCK_PATTERN.matcher(pomXml);
        while (propsMatcher.find()) {
            int blockOffset = propsMatcher.start(1);
            Matcher entryMatcher = XML_PROP_ENTRY_PATTERN.matcher(propsMatcher.group(1));
            while (entryMatcher.find()) {
                int startLine = lineNumberAtOffset(pomXml, blockOffset + entryMatcher.start());
                int endLine = lineNumberAtOffset(pomXml, blockOffset + entryMatcher.end());
                if (overlapsChangedLine(startLine, endLine, changedNewLines)) {
                    changed.add(entryMatcher.group(1).trim());
                }
            }
        }
        return changed;
    }

    private static boolean overlapsChangedLine(int startLine, int endLine, Set<Integer> changedNewLines) {
        for (int line = startLine; line <= endLine; line++) {
            if (changedNewLines.contains(line)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReferencingChangedProperty(String rawVersion, Set<String> changedProperties) {
        if (changedProperties.isEmpty()) {
            return false;
        }
        Matcher refMatcher = PROPERTY_REF_PATTERN.matcher(rawVersion);
        if (refMatcher.matches()) {
            return changedProperties.contains(refMatcher.group(1).trim());
        }
        return false;
    }

    private static void addCoordinateIfValid(
        String block,
        Map<String, String> properties,
        Set<DependencyCoordinate> results
    ) {
        Optional<String> groupId = extractTag(GROUP_ID_PATTERN, block);
        Optional<String> artifactId = extractTag(ARTIFACT_ID_PATTERN, block);
        Optional<String> version = extractTag(VERSION_PATTERN, block)
            .map(raw -> resolveVersion(raw, properties));
        if (groupId.isPresent() && artifactId.isPresent() && version.isPresent() && !version.get().startsWith("${")) {
            results.add(new DependencyCoordinate(MAVEN_ECOSYSTEM, groupId.get() + ":" + artifactId.get(), version.get()));
        }
    }

    private static Map<String, PomDiffChunk> collectPomDiffChunks(String unifiedDiff) {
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
        if (state.current.isEmpty()) {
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
        private Optional<PomDiffChunk> current = Optional.empty();
        private int currentNewLine = -1;

        private DiffScanState(Map<String, PomDiffChunk> chunks) {
            this.chunks = chunks;
        }

        private void resetChunk() {
            this.current = Optional.empty();
            this.currentNewLine = -1;
        }

        private void selectTargetPath(String path) {
            boolean safeRel = !path.startsWith("/") && !path.contains("..");
            if (safeRel && (path.equals(MavenBuildSystem.POM_XML) || path.endsWith("/" + MavenBuildSystem.POM_XML))) {
                this.current = Optional.of(chunks.computeIfAbsent(path, _ -> new PomDiffChunk()));
            } else {
                this.current = Optional.empty();
            }
            this.currentNewLine = -1;
        }

        private void recordAddedLine(String content) {
            PomDiffChunk chunk = current.orElseThrow();
            chunk.addedLines().append(content).append('\n');
            if (currentNewLine > 0) {
                chunk.changedNewLines().add(currentNewLine);
                currentNewLine++;
            }
        }
    }

    private static Optional<Path> resolveSafePom(Path projectRoot, String relPath) {
        if (isNull(projectRoot) || isNull(relPath) || relPath.isBlank()) {
            return Optional.empty();
        }
        Path candidate = projectRoot.resolve(relPath).normalize();
        if (!candidate.startsWith(projectRoot.normalize())) {
            return Optional.empty();
        }
        if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(candidate)) {
            return Optional.empty();
        }
        return Optional.of(candidate);
    }

    private static Optional<String> readPomSafely(Path pom) {
        try {
            return Optional.of(PathGuard.readRegularFileBounded(pom, PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES));
        } catch (IOException | SecurityException _) {
            return Optional.empty();
        }
    }

    private static Map<String, String> loadPomProperties(Path pom) {
        return readPomSafely(pom)
            .map(MavenPomDependencyExtractor::extractPropertiesFromXml)
            .orElseGet(Map::of);
    }

    private static Map<String, String> extractPropertiesFromXml(String xml) {
        Matcher propsBlock = PROPERTIES_BLOCK_PATTERN.matcher(xml);
        if (!propsBlock.find()) {
            return Map.of();
        }
        Map<String, String> props = new HashMap<>();
        Matcher entry = XML_PROP_ENTRY_PATTERN.matcher(propsBlock.group(1));
        while (entry.find()) {
            props.put(entry.group(1).trim(), entry.group(2).trim());
        }
        return props;
    }

    private static int lineNumberAtOffset(String text, int offset) {
        int line = 1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static Optional<String> extractTag(Pattern pattern, String content) {
        Matcher matcher = pattern.matcher(content);
        if (!matcher.find()) {
            return Optional.empty();
        }
        String value = matcher.group(1).trim();
        if (value.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(value);
    }

    private static String resolveVersion(String rawVersion, Map<String, String> properties) {
        Matcher refMatcher = PROPERTY_REF_PATTERN.matcher(rawVersion);
        if (refMatcher.matches()) {
            String propName = refMatcher.group(1).trim();
            return properties.getOrDefault(propName, rawVersion);
        }
        return rawVersion;
    }

    private record PomDiffChunk(StringBuilder addedLines, Set<Integer> changedNewLines) {
        PomDiffChunk() {
            this(new StringBuilder(), new HashSet<>());
        }
    }
}
