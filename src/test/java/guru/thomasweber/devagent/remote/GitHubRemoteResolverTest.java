package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.testutil.ProcessResultMother;
import guru.thomasweber.devagent.workspace.SubprocessExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GitHubRemoteResolverTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @ParameterizedTest
    @CsvSource({
        "https://github.com/thoweber/dev-agent.git, github.com, thoweber, dev-agent",
        "git@github.com:thoweber/dev-agent.git, github.com, thoweber, dev-agent",
        "ssh://git@github.com/thoweber/dev-agent, github.com, thoweber, dev-agent",
        "ssh://git@github.com:2222/thoweber/dev-agent.git, github.com, thoweber, dev-agent"
    })
    @DisplayName("Given github.com origin URL - when resolved - then extracts normalized coordinate and API URLs")
    void givenGitHubRemoteUrl_whenResolved_thenExtractsCoordinate(
        String remoteUrl,
        String expectedHost,
        String expectedOwner,
        String expectedRepo
    ) {
        SubprocessExecutor subprocess = mock(SubprocessExecutor.class);
        when(subprocess.execute(eq(List.of("git", "config", "--get", "remote.origin.url")), eq(tempDir), any()))
            .thenReturn(ProcessResultMother.success(remoteUrl + "\n"));
        DevAgentConfig config = configLoader.loadFromYaml("");
        GitHubRemoteResolver resolver = new GitHubRemoteResolver(subprocess);

        Optional<GitHubCoordinate> result = resolver.resolve(tempDir, config.delivery().github());

        assertThat(result).isPresent();
        GitHubCoordinate coord = result.get();
        assertThat(coord.host()).isEqualTo(expectedHost);
        assertThat(coord.owner()).isEqualTo(expectedOwner);
        assertThat(coord.repo()).isEqualTo(expectedRepo);
        assertThat(coord.apiBaseUrl()).isEqualTo("https://api.github.com");
        assertThat(coord.graphqlUrl()).isEqualTo("https://api.github.com/graphql");
    }

    @Test
    @DisplayName("Given lookalike github hostname without explicit override - when resolved - then returns empty to prevent token leakage")
    void givenLookalikeGitHubHostWithoutOverride_whenResolved_thenRejectsCredentialHost() {
        SubprocessExecutor subprocess = mock(SubprocessExecutor.class);
        when(subprocess.execute(eq(List.of("git", "config", "--get", "remote.origin.url")), eq(tempDir), any()))
            .thenReturn(ProcessResultMother.success("https://user:secret@github.attacker.example/org/app.git"));
        DevAgentConfig config = configLoader.loadFromYaml("");
        GitHubRemoteResolver resolver = new GitHubRemoteResolver(subprocess);

        assertThat(resolver.resolve(tempDir, config.delivery().github())).isEmpty();
    }

    @Test
    @DisplayName("Given explicit HTTPS GHE or loopback api-base-url override - when resolved - then validates and uses override URL")
    void givenExplicitApiOverride_whenResolved_thenUsesValidatedOverride() {
        SubprocessExecutor subprocess = mock(SubprocessExecutor.class);
        when(subprocess.execute(eq(List.of("git", "config", "--get", "remote.origin.url")), eq(tempDir), any()))
            .thenReturn(ProcessResultMother.success("http://127.0.0.1:8089/thoweber/dev-agent.git"))
            .thenReturn(ProcessResultMother.success("https://ghe.enterprise.local/org/app.git"));

        DevAgentConfig loopbackConfig = configLoader.loadFromYaml("""
            agent:
              delivery:
                github:
                  api-base-url: "http://127.0.0.1:18089/"
            """);
        DevAgentConfig gheConfig = configLoader.loadFromYaml("""
            agent:
              delivery:
                github:
                  api-base-url: "https://ghe.enterprise.local/api/v3/"
            """);
        GitHubRemoteResolver resolver = new GitHubRemoteResolver(subprocess);

        Optional<GitHubCoordinate> local = resolver.resolve(tempDir, loopbackConfig.delivery().github());
        assertThat(local).isPresent();
        assertThat(local.get().apiBaseUrl()).isEqualTo("http://127.0.0.1:18089");
        assertThat(local.get().graphqlUrl()).isEqualTo("http://127.0.0.1:18089/graphql");

        Optional<GitHubCoordinate> ghe = resolver.resolve(tempDir, gheConfig.delivery().github());
        assertThat(ghe).isPresent();
        assertThat(ghe.get().apiBaseUrl()).isEqualTo("https://ghe.enterprise.local/api/v3");
        assertThat(ghe.get().graphqlUrl()).isEqualTo("https://ghe.enterprise.local/api/v3/graphql");
    }

    @Test
    @DisplayName("Given insecure non-loopback api-base-url override - when resolved - then throws RemoteException")
    void givenInsecureOverride_whenResolved_thenThrowsRemoteException() {
        SubprocessExecutor subprocess = mock(SubprocessExecutor.class);
        when(subprocess.execute(eq(List.of("git", "config", "--get", "remote.origin.url")), eq(tempDir), any()))
            .thenReturn(ProcessResultMother.success("https://github.com/thoweber/dev-agent.git"));
        DevAgentConfig insecureConfig = configLoader.loadFromYaml("""
            agent:
              delivery:
                github:
                  api-base-url: "http://attacker.example/api"
            """);
        GitHubRemoteResolver resolver = new GitHubRemoteResolver(subprocess);

        DevAgentConfig.DeliveryConfig.GithubConfig githubConfig = insecureConfig.delivery().github();
        assertThatThrownBy(() -> resolver.resolve(tempDir, githubConfig))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("insecure http");
    }

    @Test
    @DisplayName("Given malformed, missing, or non-GitHub remote URL - when resolved - then returns empty")
    void givenInvalidOrNonGitHubRemote_whenResolved_thenReturnsEmpty() {
        SubprocessExecutor subprocess = mock(SubprocessExecutor.class);
        when(subprocess.execute(any(), eq(tempDir), any()))
            .thenReturn(ProcessResultMother.success("https://gitlab.com/org/repo.git"))
            .thenReturn(ProcessResultMother.failure(1, "No remote"))
            .thenReturn(ProcessResultMother.success("https://github.com/owner/group/subrepo.git"))
            .thenReturn(ProcessResultMother.success("not-a-valid-url"))
            .thenReturn(ProcessResultMother.success("https:///missing-host/repo.git"))
            .thenReturn(ProcessResultMother.success("https://github.com/thoweber/"));
        DevAgentConfig config = configLoader.loadFromYaml("");
        GitHubRemoteResolver resolver = new GitHubRemoteResolver(subprocess);

        DevAgentConfig.DeliveryConfig.GithubConfig githubConfig = config.delivery().github();
        assertThatThrownBy(() -> resolver.resolve(null, githubConfig))
            .isInstanceOf(NullPointerException.class);
        assertThat(resolver.resolve(tempDir, config.delivery().github())).isEmpty();
        assertThat(resolver.resolve(tempDir, config.delivery().github())).isEmpty();
        assertThat(resolver.resolve(tempDir, config.delivery().github())).isEmpty();
        assertThat(resolver.resolve(tempDir, config.delivery().github())).isEmpty();
        assertThat(resolver.resolve(tempDir, config.delivery().github())).isEmpty();
        assertThat(resolver.resolve(tempDir, config.delivery().github())).isEmpty();
    }

    @Test
    @DisplayName("Given blank api-base-url override or null githubConfig - when resolved for github.com - then falls back to default endpoint")
    void givenBlankOverrideOrNullConfig_whenResolved_thenUsesDefault() {
        SubprocessExecutor subprocess = mock(SubprocessExecutor.class);
        when(subprocess.execute(any(), eq(tempDir), any()))
            .thenReturn(ProcessResultMother.success("https://github.com/thoweber/dev-agent.git"));
        DevAgentConfig blankApi = configLoader.loadFromYaml("""
            agent:
              delivery:
                github:
                  api-base-url: "   "
            """);
        GitHubRemoteResolver resolver = new GitHubRemoteResolver(subprocess);

        DevAgentConfig.DeliveryConfig.GithubConfig defaultGithub = configLoader.loadFromYaml("").delivery().github();
        assertThat(resolver.resolve(tempDir, blankApi.delivery().github()))
            .hasValueSatisfying(coord -> assertThat(coord.apiBaseUrl()).isEqualTo("https://api.github.com"));
        assertThat(resolver.resolve(tempDir, defaultGithub))
            .hasValueSatisfying(coord -> assertThat(coord.apiBaseUrl()).isEqualTo("https://api.github.com"));

        when(subprocess.execute(any(), eq(tempDir), any()))
            .thenReturn(ProcessResultMother.success("https://github.com//thoweber/dev-agent/"))
            .thenReturn(ProcessResultMother.success("https://user@/thoweber/dev-agent.git"))
            .thenReturn(ProcessResultMother.success("   "));
        assertThat(resolver.resolve(tempDir, defaultGithub))
            .hasValueSatisfying(coord -> assertThat(coord.repo()).isEqualTo("dev-agent"));
        assertThat(resolver.resolve(tempDir, defaultGithub)).isEmpty();
        assertThat(resolver.resolve(tempDir, defaultGithub)).isEmpty();
        assertThat(new GitHubRemoteResolver()).isNotNull();
    }
}
