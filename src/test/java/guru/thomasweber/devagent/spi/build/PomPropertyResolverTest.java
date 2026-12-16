package guru.thomasweber.devagent.spi.build;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PomPropertyResolverTest {

    @Test
    @DisplayName("Given POM XML with properties block - when extractPropertiesFromXml and resolveVersion - then resolves references")
    void givenPropertiesBlock_whenExtractAndResolve_thenResolvesReferences() {
        String xml = """
            <project>
              <properties>
                <quarkus.version>3.40.1</quarkus.version>
              </properties>
            </project>
            """;

        Map<String, String> props = PomPropertyResolver.extractPropertiesFromXml(xml);
        assertThat(props).containsEntry("quarkus.version", "3.40.1");
        assertThat(PomPropertyResolver.resolveVersion("${quarkus.version}", props)).isEqualTo("3.40.1");
        assertThat(PomPropertyResolver.resolveVersion("1.0.0", props)).isEqualTo("1.0.0");
    }

    @Test
    @DisplayName("Given changed lines overlapping property - when findChangedPropertyNames and isReferencingChangedProperty - then detects change")
    void givenChangedLines_whenFindChangedProperties_thenDetectsReference() {
        String xml = "<project>\n  <properties>\n    <lib.version>2.0.0</lib.version>\n  </properties>\n</project>\n";

        Set<String> changed = PomPropertyResolver.findChangedPropertyNames(xml, Set.of(3));
        assertThat(changed).containsExactly("lib.version");
        assertThat(PomPropertyResolver.isReferencingChangedProperty("${lib.version}", changed)).isTrue();
        assertThat(PomPropertyResolver.isReferencingChangedProperty("1.0.0", changed)).isFalse();
    }
}
