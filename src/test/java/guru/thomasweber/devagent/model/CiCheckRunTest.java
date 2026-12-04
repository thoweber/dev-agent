package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CiCheckRunTest {

    @Test
    @DisplayName("Given CiCheckRun builder - when built and copied - then retains run metadata")
    void givenBuilder_whenBuilt_thenRetainsMetadata() {
        CiCheckRun run = CiCheckRun.builder()
            .id(101L)
            .name("build")
            .status("completed")
            .conclusion("failure")
            .detailsUrl("https://github.com/org/repo/runs/101")
            .logExcerpt("[ERROR] Compilation failed")
            .build();

        assertThat(run.id()).isEqualTo(101L);
        assertThat(run.name()).isEqualTo("build");
        assertThat(run.conclusion()).isEqualTo("failure");
        assertThat(run.toBuilder().conclusion("success").build().conclusion()).isEqualTo("success");
    }
}
