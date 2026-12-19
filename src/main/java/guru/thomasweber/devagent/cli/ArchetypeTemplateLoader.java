package guru.thomasweber.devagent.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

import static java.util.Objects.isNull;

/**
 * Loads declarative archetype configuration and rule templates bundled under
 * {@code classpath:harness-templates/**} so native AOT builds carry zero hardcoded rule prose.
 */
final class ArchetypeTemplateLoader {

    private static final String TEMPLATES_ROOT = "harness-templates/";

    private ArchetypeTemplateLoader() {
    }

    static String loadYamlConfig(ArchetypeType archetype) {
        String template = readResource(TEMPLATES_ROOT + "dev-agent.yaml.template");
        boolean contractEnabled = archetype == ArchetypeType.FULLSTACK_ANGULAR;
        return template
            .replace("{{ARCHETYPE_ID}}", archetype.getId())
            .replace("{{CONTRACT_ENABLED}}", Boolean.toString(contractEnabled));
    }

    static String loadRule(ArchetypeType archetype, String fileName) {
        return readResource(TEMPLATES_ROOT + archetype.getId() + "/" + fileName);
    }

    private static String readResource(String resourcePath) {
        ClassLoader loader = ArchetypeTemplateLoader.class.getClassLoader();
        try (InputStream stream = loader.getResourceAsStream(resourcePath)) {
            if (isNull(stream)) {
                throw new IllegalStateException("Missing bundled harness template resource: " + resourcePath);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read bundled harness template: " + resourcePath, ex);
        }
    }
}
