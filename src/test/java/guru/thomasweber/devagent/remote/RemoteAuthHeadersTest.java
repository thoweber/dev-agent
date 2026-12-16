package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RemoteAuthHeadersTest {

    @Test
    @DisplayName("Given GitHub and Sonar tokens - when formatting headers - then produces Bearer, Basic, or empty")
    void givenTokens_whenFormatting_thenProducesExpectedHeader() {
        assertThat(RemoteAuthHeaders.formatBearerAuth(" abc ")).contains("Bearer abc");
        assertThat(RemoteAuthHeaders.formatBearerAuth(" ")).isEmpty();
        assertThat(RemoteAuthHeaders.formatBearerAuth("")).isEmpty();
        assertThatThrownBy(() -> RemoteAuthHeaders.formatBearerAuth(null))
            .isInstanceOf(NullPointerException.class);

        assertThat(RemoteAuthHeaders.formatSonarBasicAuth(" squ_123 "))
            .isPresent()
            .get()
            .asString()
            .startsWith("Basic ");
        assertThat(RemoteAuthHeaders.formatSonarBasicAuth(" ")).isEmpty();
        assertThat(RemoteAuthHeaders.formatSonarBasicAuth("")).isEmpty();
        assertThatThrownBy(() -> RemoteAuthHeaders.formatSonarBasicAuth(null))
            .isInstanceOf(NullPointerException.class);
    }
}
