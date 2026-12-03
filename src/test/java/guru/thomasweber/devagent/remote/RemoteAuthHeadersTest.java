package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RemoteAuthHeadersTest {

    @Test
    @DisplayName("Given GitHub and Sonar tokens - when formatting headers - then produces Bearer, Basic, or null")
    void givenTokens_whenFormatting_thenProducesExpectedHeader() {
        assertThat(RemoteAuthHeaders.formatBearerAuth(" abc ")).isEqualTo("Bearer abc");
        assertThat(RemoteAuthHeaders.formatBearerAuth(" ")).isNull();
        assertThat(RemoteAuthHeaders.formatBearerAuth(null)).isNull();

        assertThat(RemoteAuthHeaders.formatSonarBasicAuth(" squ_123 ")).startsWith("Basic ");
        assertThat(RemoteAuthHeaders.formatSonarBasicAuth(" ")).isNull();
        assertThat(RemoteAuthHeaders.formatSonarBasicAuth(null)).isNull();
    }
}
