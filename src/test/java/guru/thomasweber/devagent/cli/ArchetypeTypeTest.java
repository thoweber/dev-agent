package guru.thomasweber.devagent.cli;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArchetypeTypeTest {

    @Test
    @DisplayName("Given archetype identifiers and names - when fromString called - then resolves case-insensitively or defaults on blank")
    void givenArchetypeStrings_whenFromString_thenResolvesOrDefaults() {
        assertThat(ArchetypeType.fromString("   ")).isEqualTo(ArchetypeType.REST_PANACHE);
        assertThat(ArchetypeType.fromString("rest-panache")).isEqualTo(ArchetypeType.REST_PANACHE);
        assertThat(ArchetypeType.fromString(" REACTIVE-MESSAGING ")).isEqualTo(ArchetypeType.REACTIVE_MESSAGING);
        assertThat(ArchetypeType.fromString("FULLSTACK_ANGULAR")).isEqualTo(ArchetypeType.FULLSTACK_ANGULAR);
        assertThat(ArchetypeType.fromString("modulith")).isEqualTo(ArchetypeType.MODULITH);
        assertThat(ArchetypeType.MODULITH.getId()).isEqualTo("modulith");
    }

    @Test
    @DisplayName("Given unknown archetype profile - when fromString called - then throws IllegalArgumentException listing valid options")
    void givenUnknownArchetype_whenFromString_thenThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> ArchetypeType.fromString("spring-mvc"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Unknown archetype profile")
            .hasMessageContaining("rest-panache");
    }
}
