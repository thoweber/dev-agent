package guru.thomasweber.devagent.cli;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArchetypeTemplateLoaderTest {

    @ParameterizedTest
    @EnumSource(ArchetypeType.class)
    @DisplayName("Given each supported archetype - when loading YAML config - then substitutes archetype ID and contract flag")
    void testLoadYamlConfigForAllArchetypes(ArchetypeType archetype) {
        String yaml = ArchetypeTemplateLoader.loadYamlConfig(archetype);

        assertThat(yaml)
            .contains("Archetype: " + archetype.getId())
            .doesNotContain("{{ARCHETYPE_ID}}", "{{CONTRACT_ENABLED}}");
        boolean expectedContract = archetype == ArchetypeType.FULLSTACK_ANGULAR;
        assertThat(yaml).contains("enabled: " + expectedContract);
    }

    @Test
    @DisplayName("Given missing rule resource name - when loading rule - then throws IllegalStateException")
    void testMissingRuleThrowsExplicitly() {
        assertThatThrownBy(() -> ArchetypeTemplateLoader.loadRule(ArchetypeType.REST_PANACHE, "does-not-exist.md"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Missing bundled harness template resource");
    }
}
