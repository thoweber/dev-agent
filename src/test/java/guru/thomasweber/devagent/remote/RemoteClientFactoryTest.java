package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RemoteClientFactoryTest {

    @Test
    @DisplayName("Given insecure or missing endpoint URI - when building client - then validator rejects with RemoteException")
    void givenInvalidEndpointUri_whenCreatingClients_thenThrowsRemoteException() {
        RemoteClientFactory factory = new RemoteClientFactory(new SecretRedactionFilter());

        assertThatThrownBy(() -> factory.createGitHubRestClient("http://api.github.com"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("insecure http");
        assertThatThrownBy(() -> factory.createSonarCloudRestClient(" "))
            .isInstanceOf(RemoteException.class);
    }

    @Test
    @DisplayName("Given plain JVM without Quarkus REST runtime - when building clients - then wraps client init errors with redacted URI")
    void givenPlainJvmClientInit_whenBuildingClients_thenWrapsFailuresSafely() {
        RemoteClientFactory plainFactory = new RemoteClientFactory();

        assertThatThrownBy(() -> plainFactory.createGitHubRestClient("https://api.github.com"))
            .isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> plainFactory.createNoRedirectGitHubRestClient("https://api.github.com"))
            .isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> plainFactory.createGitHubGraphQlClient("https://api.github.com/graphql"))
            .isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> plainFactory.createSonarCloudRestClient("https://sonarcloud.io"))
            .isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> plainFactory.createOsvRestClient("https://api.osv.dev"))
            .isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> plainFactory.createGitHubRestClient("https://token:ghp_1234567890abcdefghijklmnopqrstuvwxyz1234@api.github.com"))
            .isInstanceOf(RemoteException.class)
            .hasMessageNotContaining("ghp_1234567890");
    }
}
