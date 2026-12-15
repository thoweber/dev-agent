package guru.thomasweber.devagent.config;

import guru.thomasweber.devagent.workspace.PathGuard;
import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.source.yaml.YamlConfigSource;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Loads and validates {@link DevAgentConfig} declarative configuration from YAML sources.
 */
@ApplicationScoped
public class DevAgentConfigLoader {

    private static final String DEFAULT_GITHUB_API_URL = "https://api.github.com";
    private static final String DEFAULT_SONAR_HOST_URL = "https://sonarcloud.io";
    private static final String DEFAULT_OSV_API_URL = "https://api.osv.dev";
    public static final String DEFAULT_LESSONS_DIR = ".agents/lessons";
    public static final String DEFAULT_LEARNED_RULES_DIR = ".agents/rules/learned";

    public DevAgentConfig loadForWorkspace(Path repoRoot) {
        if (isNull(repoRoot)) {
            return loadFromYaml("");
        }
        DevAgentConfig config = load(repoRoot.resolve(".agents").resolve("dev-agent.yaml"));
        validateWorkspaceEndpointPolicy(config);
        validateWorkspaceLearningPolicy(config.learning());
        return config;
    }

    public DevAgentConfig load(Path configFile) {
        if (isNull(configFile)) {
            return loadFromYaml("");
        }
        if (Files.isSymbolicLink(configFile)) {
            throw new SecurityException("Refusing to read symbolic link configuration file: " + configFile);
        }
        if (!Files.isRegularFile(configFile, LinkOption.NOFOLLOW_LINKS)) {
            return loadFromYaml("");
        }
        try {
            String content = PathGuard.readRegularFileBounded(configFile, PathGuard.DEFAULT_MAX_TEXT_FILE_BYTES);
            return loadFromYaml(content);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read configuration file: " + configFile, e);
        }
    }

    public DevAgentConfig loadFromYaml(String yamlContent) {
        SmallRyeConfigBuilder builder = new SmallRyeConfigBuilder()
            .addDefaultInterceptors()
            .addDiscoveredConverters()
            .withMapping(DevAgentConfig.class)
            .withValidateUnknown(false);

        if (nonNull(yamlContent) && !yamlContent.isBlank()) {
            builder.withSources(new YamlConfigSource("dev-agent.yaml", yamlContent));
        }

        SmallRyeConfig config = builder.build();
        return config.getConfigMapping(DevAgentConfig.class);
    }

    private static void validateWorkspaceEndpointPolicy(DevAgentConfig config) {
        String githubApi = normalizeEndpoint(config.delivery().github().apiBaseUrl());
        if (!DEFAULT_GITHUB_API_URL.equalsIgnoreCase(githubApi)) {
            throw new SecurityException(
                "Workspace .agents/dev-agent.yaml must not override agent.delivery.github.api-base-url (CWE-200)"
            );
        }
        String sonarHost = normalizeEndpoint(config.delivery().sonar().hostUrl());
        if (!DEFAULT_SONAR_HOST_URL.equalsIgnoreCase(sonarHost)) {
            throw new SecurityException(
                "Workspace .agents/dev-agent.yaml must not override agent.delivery.sonar.host-url (CWE-200)"
            );
        }
        String osvApi = normalizeEndpoint(config.preCommit().osv().apiBaseUrl());
        if (!DEFAULT_OSV_API_URL.equalsIgnoreCase(osvApi)) {
            throw new SecurityException(
                "Workspace .agents/dev-agent.yaml must not override agent.pre-commit.osv.api-base-url (CWE-200)"
            );
        }
    }

    public static void validateWorkspaceLearningPolicy(DevAgentConfig.LearningConfig learning) {
        if (isNull(learning)) {
            return;
        }
        normalizeLessonsDir(learning.lessonsDir());
        normalizeLearnedRulesDir(learning.learnedRulesDir());
    }

    public static String normalizeLessonsDir(String rawDir) {
        return normalizeContainedLearningDir(rawDir, DEFAULT_LESSONS_DIR, "agent.learning.lessons-dir");
    }

    public static String normalizeLearnedRulesDir(String rawDir) {
        return normalizeContainedLearningDir(rawDir, DEFAULT_LEARNED_RULES_DIR, "agent.learning.learned-rules-dir");
    }

    private static String normalizeContainedLearningDir(String rawDir, String requiredPrefix, String propertyName) {
        if (isNull(rawDir) || rawDir.isBlank()) {
            return requiredPrefix;
        }
        String replaced = rawDir.trim().replace('\\', '/');
        while (replaced.endsWith("/") && replaced.length() > 1) {
            replaced = replaced.substring(0, replaced.length() - 1);
        }
        if (replaced.startsWith("/") || Path.of(replaced).isAbsolute()) {
            throw new SecurityException("Workspace " + propertyName + " must be relative under " + requiredPrefix);
        }
        for (String segment : replaced.split("/")) {
            if ("..".equals(segment)) {
                throw new SecurityException("Workspace " + propertyName + " must not contain '..' traversal");
            }
        }
        String normalized = Path.of(replaced).normalize().toString().replace('\\', '/');
        if (!normalized.equals(requiredPrefix) && !normalized.startsWith(requiredPrefix + "/")) {
            throw new SecurityException(
                "Workspace " + propertyName + " must stay confined within " + requiredPrefix + " (CWE-22): " + rawDir
            );
        }
        return normalized;
    }

    private static String normalizeEndpoint(String url) {
        String clean = url.trim().toLowerCase(Locale.ROOT);
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean;
    }
}
