package guru.thomasweber.devagent.spi.build;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts and resolves Maven {@code <properties>} entries and {@code ${...}} references in {@code pom.xml}.
 */
final class PomPropertyResolver {

    private static final Pattern PROPERTY_REF_PATTERN = Pattern.compile("^\\$\\{([^}]+)}$");
    private static final Pattern XML_PROP_ENTRY_PATTERN = Pattern.compile("<([a-zA-Z0-9_.-]+)>([^<]+)</\\1>");
    private static final Pattern PROPERTIES_BLOCK_PATTERN = Pattern.compile("(?s)<properties>(.*?)</properties>");

    private PomPropertyResolver() {}

    static Map<String, String> extractPropertiesFromXml(String xml) {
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

    static Set<String> findChangedPropertyNames(String pomXml, Set<Integer> changedNewLines) {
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

    static boolean isReferencingChangedProperty(String rawVersion, Set<String> changedProperties) {
        if (changedProperties.isEmpty()) {
            return false;
        }
        Matcher refMatcher = PROPERTY_REF_PATTERN.matcher(rawVersion);
        if (refMatcher.matches()) {
            return changedProperties.contains(refMatcher.group(1).trim());
        }
        return false;
    }

    static String resolveVersion(String rawVersion, Map<String, String> properties) {
        Matcher refMatcher = PROPERTY_REF_PATTERN.matcher(rawVersion);
        if (refMatcher.matches()) {
            String propName = refMatcher.group(1).trim();
            return properties.getOrDefault(propName, rawVersion);
        }
        return rawVersion;
    }

    static boolean overlapsChangedLine(int startLine, int endLine, Set<Integer> changedNewLines) {
        for (int line = startLine; line <= endLine; line++) {
            if (changedNewLines.contains(line)) {
                return true;
            }
        }
        return false;
    }

    static int lineNumberAtOffset(String text, int offset) {
        int line = 1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }
}
