package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GitHubCoordinateTest {

    @Test
    @DisplayName("Given GitHubCoordinate builder - when built and copied via toBuilder - then retains fields")
    void givenBuilder_whenBuilt_thenRetainsFields() {
        GitHubCoordinate coord = GitHubCoordinate.builder()
            .host("github.com")
            .owner("thoweber")
            .repo("dev-agent")
            .apiBaseUrl("https://api.github.com")
            .graphqlUrl("https://api.github.com/graphql")
            .build();

        assertThat(coord.host()).isEqualTo("github.com");
        assertThat(coord.owner()).isEqualTo("thoweber");
        assertThat(coord.repo()).isEqualTo("dev-agent");
        assertThat(coord.apiBaseUrl()).isEqualTo("https://api.github.com");
        assertThat(coord.graphqlUrl()).isEqualTo("https://api.github.com/graphql");
        assertThat(coord.toBuilder().repo("other").build().repo()).isEqualTo("other");
    }
}
