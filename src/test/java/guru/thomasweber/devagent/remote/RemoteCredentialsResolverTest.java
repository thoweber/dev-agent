package guru.thomasweber.devagent.remote;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RemoteCredentialsResolverTest {

    @Test
    @DisplayName("Given environment variables - when resolving GitHub and Sonar tokens - then prefers GITHUB_TOKEN then GH_TOKEN")
    void givenEnvironmentTokens_whenResolved_thenReturnsExpectedTokens() {
        RemoteCredentialsResolver primary = new RemoteCredentialsResolver(
            Map.of("GITHUB_TOKEN", "ghp_primary", "GH_TOKEN", "ghp_fallback", "SONAR_TOKEN", "squ_token")::get
        );
        RemoteCredentialsResolver fallback = new RemoteCredentialsResolver(
            Map.of("GH_TOKEN", "ghp_fallback")::get
        );
        RemoteCredentialsResolver emptyEnv = new RemoteCredentialsResolver(
            Map.of("GITHUB_TOKEN", "  ", "GH_TOKEN", " ", "SONAR_TOKEN", "   ")::get
        );

        assertThat(primary.resolveGitHubToken()).contains("ghp_primary");
        assertThat(primary.resolveSonarToken()).contains("squ_token");
        assertThat(fallback.resolveGitHubToken()).contains("ghp_fallback");
        assertThat(fallback.resolveSonarToken()).isEmpty();
        assertThat(emptyEnv.resolveGitHubToken()).isEmpty();
        assertThat(emptyEnv.resolveSonarToken()).isEmpty();
        assertThat(new RemoteCredentialsResolver()).isNotNull();
    }
}
