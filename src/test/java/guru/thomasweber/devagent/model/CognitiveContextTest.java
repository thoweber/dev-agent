package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CognitiveContextTest {

    @Test
    @DisplayName("Given null components or empty factory - when CognitiveContext built - then normalizes defaults and makes adrs unmodifiable")
    void givenNullComponents_whenBuilt_thenNormalizesDefaultsSafely() {
        CognitiveContext empty = CognitiveContext.empty();
        assertThat(empty.rulesContext()).isEmpty();
        assertThat(empty.adrs()).isEmpty();
        assertThat(empty.formattedAdrs()).isEmpty();
        assertThat(empty.frameworkGuidance()).isEmpty();
        List<ArchitecturalRecord> emptyAdrs = empty.adrs();
        assertThatThrownBy(emptyAdrs::clear).isInstanceOf(UnsupportedOperationException.class);

        ArchitecturalRecord adr = ArchitecturalRecord.builder()
            .id("ADR-001")
            .title("ADR-001")
            .content("Hexagonal architecture")
            .build();
        CognitiveContext populated = CognitiveContext.builder()
            .rulesContext("Rules")
            .adrs(List.of(adr))
            .formattedAdrs("- ADR-001")
            .frameworkGuidance("Quarkus")
            .build();
        assertThat(populated.rulesContext()).isEqualTo("Rules");
        assertThat(populated.adrs()).containsExactly(adr);
        assertThat(populated.formattedAdrs()).isEqualTo("- ADR-001");
        assertThat(populated.frameworkGuidance()).isEqualTo("Quarkus");
    }
}
