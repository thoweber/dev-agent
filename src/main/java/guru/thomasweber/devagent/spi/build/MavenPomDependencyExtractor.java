package guru.thomasweber.devagent.spi.build;

import guru.thomasweber.devagent.model.DependencyCoordinate;
import guru.thomasweber.devagent.workspace.PathGuard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts added or updated Maven dependency coordinates from {@code pom.xml} unified diffs
 * for OSV.dev pre-commit auditing (ADR-018).
 */
final class MavenPomDependencyExtractor {

    private static final String MAVEN_ECOSYSTEM = "Maven";
    private static final Pattern DEPENDENCY_BLOCK_PATTERN = Pattern.compile("(?s)<dependency>(.*?)</dependency>");
    private static final Pattern GROUP_ID_PATTERN = Pattern.compile("<groupId>([^<]+)</groupId>");
    private static final Pattern ARTIFACT_ID_PATTERN = Pattern.compile("<artifactId>([^<]+)</artifactId>");
    private static final Pattern VERSION_PATTERN = Pattern.compile("<version>([^<]+)</version>");

    private MavenPomDependencyExtractor() {}

    static List<DependencyCoordinate> extractChangedDependencies(String unifiedDiff, Path projectRoot) {
        if (unifiedDiff.isBlank()) {
            return List.of();
        }
        Map<String, PomUnifiedDiffParser.PomDiffChunk> pomChunks = PomUnifiedDiffParser.collectPomDiffChunks(unifiedDiff);
        if (pomChunks.isEmpty()) {
            return List.of();
        }

        Map<String, String> rootProperties = resolveSafePom(projectRoot, MavenBuildSystem.POM_XML)
            .flatMap(MavenPomDependencyExtractor::readPomSafely)
            .map(PomPropertyResolver::extractPropertiesFromXml)
            .orElseGet(Map::of);
        Set<DependencyCoordinate> results = new LinkedHashSet<>();

        for (Map.Entry<String, PomUnifiedDiffParser.PomDiffChunk> entry : pomChunks.entrySet()) {
            extractChunkDependencies(projectRoot, entry.getKey(), entry.getValue(), rootProperties, results);
        }
        return new ArrayList<>(results);
    }

    private static void extractChunkDependencies(
        Path projectRoot,
        String pomRelPath,
        PomUnifiedDiffParser.PomDiffChunk chunk,
        Map<String, String> rootProperties,
        Set<DependencyCoordinate> results
    ) {
        if (chunk.addedLines().isEmpty() && chunk.changedNewLines().isEmpty()) {
            return;
        }
        Optional<String> postDiffPomXml = resolveSafePom(projectRoot, pomRelPath)
            .flatMap(MavenPomDependencyExtractor::readPomSafely);
        Map<String, String> effectiveProps = new HashMap<>(rootProperties);
        if (postDiffPomXml.isPresent()) {
            effectiveProps.putAll(PomPropertyResolver.extractPropertiesFromXml(postDiffPomXml.get()));
            extractFromPostDiffPom(postDiffPomXml.get(), chunk.changedNewLines(), effectiveProps, results);
        }
        extractFromAddedLines(chunk.addedLines().toString(), effectiveProps, results);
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
        Set<String> changedProperties = PomPropertyResolver.findChangedPropertyNames(pomXml, changedNewLines);
        Matcher depMatcher = DEPENDENCY_BLOCK_PATTERN.matcher(pomXml);
        while (depMatcher.find()) {
            int startLine = PomPropertyResolver.lineNumberAtOffset(pomXml, depMatcher.start());
            int endLine = PomPropertyResolver.lineNumberAtOffset(pomXml, depMatcher.end());
            String block = depMatcher.group(1);

            boolean lineOverlaps = PomPropertyResolver.overlapsChangedLine(startLine, endLine, changedNewLines);
            Optional<String> rawVersion = extractTag(VERSION_PATTERN, block);
            boolean propertyChanged = rawVersion.isPresent()
                && PomPropertyResolver.isReferencingChangedProperty(rawVersion.get(), changedProperties);
            if (lineOverlaps || propertyChanged) {
                addCoordinateIfValid(block, properties, results);
            }
        }
    }

    private static void addCoordinateIfValid(
        String block,
        Map<String, String> properties,
        Set<DependencyCoordinate> results
    ) {
        Optional<String> groupId = extractTag(GROUP_ID_PATTERN, block);
        Optional<String> artifactId = extractTag(ARTIFACT_ID_PATTERN, block);
        Optional<String> version = extractTag(VERSION_PATTERN, block)
            .map(raw -> PomPropertyResolver.resolveVersion(raw, properties));
        if (groupId.isPresent() && artifactId.isPresent() && version.isPresent() && !version.get().startsWith("${")) {
            results.add(new DependencyCoordinate(MAVEN_ECOSYSTEM, groupId.get() + ":" + artifactId.get(), version.get()));
        }
    }

    private static Optional<Path> resolveSafePom(Path projectRoot, String relPath) {
        if (relPath.isBlank()) {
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
}
