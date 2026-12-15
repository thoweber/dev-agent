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
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Extracts added or updated Maven dependency coordinates from {@code pom.xml} unified diffs
 * for OSV.dev pre-commit auditing (ADR-018).
 */
final class MavenPomDependencyExtractor {

    private static final String MAVEN_ECOSYSTEM = "Maven";
    private static final Pattern DIFF_HEADER_PATTERN = Pattern.compile("^\\+\\+\\+\\s+(?:b/)?(.+)$");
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
        StringBuilder addedPomLines = collectAddedPomLines(unifiedDiff);
        if (addedPomLines.isEmpty()) {
            return List.of();
        }

        Map<String, String> pomProperties = loadPomProperties(projectRoot);
        Set<DependencyCoordinate> results = new LinkedHashSet<>();

        Matcher depMatcher = DEPENDENCY_BLOCK_PATTERN.matcher(addedPomLines.toString());
        while (depMatcher.find()) {
            String block = depMatcher.group(1);
            String groupId = extractTag(GROUP_ID_PATTERN, block);
            String artifactId = extractTag(ARTIFACT_ID_PATTERN, block);
            String version = resolveVersion(extractTag(VERSION_PATTERN, block), pomProperties);
            if (nonNull(groupId) && nonNull(artifactId) && nonNull(version) && !version.startsWith("${")) {
                results.add(new DependencyCoordinate(MAVEN_ECOSYSTEM, groupId + ":" + artifactId, version));
            }
        }
        return new ArrayList<>(results);
    }

    private static StringBuilder collectAddedPomLines(String unifiedDiff) {
        StringBuilder sb = new StringBuilder();
        boolean inPomDiff = false;
        for (String line : unifiedDiff.lines().toList()) {
            if (line.startsWith("diff --git ")) {
                inPomDiff = false;
                continue;
            }
            Matcher headerMatcher = DIFF_HEADER_PATTERN.matcher(line);
            if (headerMatcher.matches()) {
                String path = headerMatcher.group(1).trim();
                inPomDiff = path.equals("pom.xml") || path.endsWith("/pom.xml");
                continue;
            }
            if (inPomDiff && line.startsWith("+") && !line.startsWith("+++")) {
                sb.append(line.substring(1)).append('\n');
            }
        }
        return sb;
    }

    private static Map<String, String> loadPomProperties(Path projectRoot) {
        if (isNull(projectRoot)) {
            return Map.of();
        }
        Path pom = projectRoot.resolve(MavenBuildSystem.POM_XML);
        if (!Files.isRegularFile(pom, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(pom)) {
            return Map.of();
        }
        try {
            String xml = PathGuard.readRegularFileBounded(pom, PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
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
        } catch (IOException | SecurityException _) {
            return Map.of();
        }
    }

    private static String extractTag(Pattern pattern, String content) {
        Matcher matcher = pattern.matcher(content);
        if (!matcher.find()) {
            return null;
        }
        String value = matcher.group(1).trim();
        return value.isEmpty() ? null : value;
    }

    private static String resolveVersion(String rawVersion, Map<String, String> properties) {
        if (isNull(rawVersion)) {
            return null;
        }
        Matcher refMatcher = PROPERTY_REF_PATTERN.matcher(rawVersion);
        if (refMatcher.matches()) {
            String propName = refMatcher.group(1).trim();
            return properties.getOrDefault(propName, rawVersion);
        }
        return rawVersion;
    }
}
