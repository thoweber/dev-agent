package guru.thomasweber.devagent.remote;

import com.sun.net.httpserver.HttpServer;
import guru.thomasweber.devagent.model.GitHubCoordinate;
import guru.thomasweber.devagent.testutil.GitHubCoordinateMother;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GitHubJobLogDownloaderTest {

    private HttpServer server;
    private int port;
    private final GitHubJobLogDownloader downloader = new GitHubJobLogDownloader(
        new RemoteClientFactory(), new RemoteEndpointValidator(), new SecretRedactionFilter()
    );

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    @DisplayName("Given job log endpoint returning 302 redirect - when downloading log - then strips Authorization header on signed URL")
    void givenRedirectingJobLog_whenDownloaded_thenStripsAuthorizationOnSignedUrl() {
        AtomicReference<String> signedAuthHeader = new AtomicReference<>();
        server.createContext("/blob/job-55.log", exchange -> {
            signedAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = "[ERROR] Compilation failed".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        GitHubCoordinate coord = GitHubCoordinateMother.localMockServer(port);
        GitHubRestClient client = mock(GitHubRestClient.class);
        Response redirectResp = mock(Response.class);
        when(redirectResp.getStatus()).thenReturn(302);
        when(redirectResp.getHeaderString("Location")).thenReturn("http://127.0.0.1:" + port + "/blob/job-55.log");
        when(client.getJobLogs("Bearer ghp_secretToken12345678901234567890123456", "thoweber", "dev-agent", 55L))
            .thenReturn(redirectResp);

        String log = downloader.downloadJobLog(client, coord, 55L, "ghp_secretToken12345678901234567890123456");

        assertThat(log).isEqualTo("[ERROR] Compilation failed");
        assertThat(signedAuthHeader.get()).isNull();
    }

    @Test
    @DisplayName("Given inline 200 job log response entities - when downloading log - then reads String, InputStream, byte[], and bounded logs")
    void givenDirectJobLogEntities_whenDownloaded_thenReadsAndBoundsEntities() {
        GitHubCoordinate coord = GitHubCoordinateMother.localMockServer(port);
        GitHubRestClient client = mock(GitHubRestClient.class);

        Response okString = mock(Response.class);
        when(okString.getStatus()).thenReturn(200);
        when(okString.hasEntity()).thenReturn(true);
        when(okString.getEntity()).thenReturn("Direct string log");

        Response okStream = mock(Response.class);
        when(okStream.getStatus()).thenReturn(200);
        when(okStream.hasEntity()).thenReturn(true);
        when(okStream.getEntity()).thenReturn(new ByteArrayInputStream("Stream log".getBytes(StandardCharsets.UTF_8)));

        Response okBytes = mock(Response.class);
        when(okBytes.getStatus()).thenReturn(200);
        when(okBytes.hasEntity()).thenReturn(true);
        when(okBytes.getEntity()).thenReturn("Bytes log".getBytes(StandardCharsets.UTF_8));

        Response okReadEntity = mock(Response.class);
        when(okReadEntity.getStatus()).thenReturn(200);
        when(okReadEntity.hasEntity()).thenReturn(true);
        when(okReadEntity.getEntity()).thenReturn(null);
        when(okReadEntity.readEntity(InputStream.class))
            .thenReturn(new ByteArrayInputStream("ReadEntity log".getBytes(StandardCharsets.UTF_8)));

        Response emptyEntity = mock(Response.class);
        when(emptyEntity.getStatus()).thenReturn(200);
        when(emptyEntity.hasEntity()).thenReturn(false);

        Response hugeString = mock(Response.class);
        when(hugeString.getStatus()).thenReturn(200);
        when(hugeString.hasEntity()).thenReturn(true);
        when(hugeString.getEntity()).thenReturn("X".repeat(10 * 1024 * 1024 + 5));

        Response hugeStream = mock(Response.class);
        when(hugeStream.getStatus()).thenReturn(200);
        when(hugeStream.hasEntity()).thenReturn(true);
        when(hugeStream.getEntity()).thenReturn(new ByteArrayInputStream(new byte[10 * 1024 * 1024 + 10]));

        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 1L)).thenReturn(okString);
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 2L)).thenReturn(okStream);
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 3L)).thenReturn(okBytes);
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 4L)).thenReturn(okReadEntity);
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 5L)).thenReturn(emptyEntity);
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 200L)).thenReturn(hugeString);
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 201L)).thenReturn(hugeStream);

        assertThat(downloader.downloadJobLog(client, coord, 1L, "tok")).isEqualTo("Direct string log");
        assertThat(downloader.downloadJobLog(client, coord, 2L, "tok")).isEqualTo("Stream log");
        assertThat(downloader.downloadJobLog(client, coord, 3L, "tok")).isEqualTo("Bytes log");
        assertThat(downloader.downloadJobLog(client, coord, 4L, "tok")).isEqualTo("ReadEntity log");
        assertThat(downloader.downloadJobLog(client, coord, 5L, "tok")).isEmpty();
        assertThat(downloader.downloadJobLog(client, coord, 200L, "tok")).endsWith("... [truncated at 10 MB]");
        assertThat(downloader.downloadJobLog(client, coord, 201L, "tok")).endsWith("... [truncated at 10 MB]");
    }

    @Test
    @DisplayName("Given unsafe redirects or failing HTTP responses - when downloading log - then rejects safely without leaking tokens")
    void givenUnsafeRedirectOrHttpFailure_whenDownloadingLog_thenThrowsSanitizedRemoteException() {
        GitHubCoordinate coord = GitHubCoordinateMother.localMockServer(port);
        GitHubRestClient client = mock(GitHubRestClient.class);

        Response missingLocation = mock(Response.class);
        when(missingLocation.getStatus()).thenReturn(302);
        when(missingLocation.getHeaderString("Location")).thenReturn(" ");
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 100L)).thenReturn(missingLocation);

        Response badScheme = mock(Response.class);
        when(badScheme.getStatus()).thenReturn(307);
        when(badScheme.getHeaderString("Location")).thenReturn("file:///etc/passwd");
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 101L)).thenReturn(badScheme);

        Response ssrfLinkLocal = mock(Response.class);
        when(ssrfLinkLocal.getStatus()).thenReturn(301);
        when(ssrfLinkLocal.getHeaderString("Location")).thenReturn("https://169.254.169.254/latest/meta-data");
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 102L)).thenReturn(ssrfLinkLocal);

        Response relativeRedirect = mock(Response.class);
        when(relativeRedirect.getStatus()).thenReturn(302);
        when(relativeRedirect.getHeaderString("Location")).thenReturn("/relative/path");
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 103L)).thenReturn(relativeRedirect);

        Response notFound = mock(Response.class);
        when(notFound.getStatus()).thenReturn(404);
        when(notFound.hasEntity()).thenReturn(true);
        when(notFound.getEntity()).thenReturn("token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234 not found");
        when(client.getJobLogs("Bearer ghp_1234567890abcdefghijklmnopqrstuvwxyz1234", "thoweber", "dev-agent", 99L))
            .thenReturn(notFound);

        server.createContext("/blob/fail.log", exchange -> {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        Response failSigned = mock(Response.class);
        when(failSigned.getStatus()).thenReturn(302);
        when(failSigned.getHeaderString("Location")).thenReturn("http://127.0.0.1:" + port + "/blob/fail.log");
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 104L)).thenReturn(failSigned);

        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 105L))
            .thenThrow(new IllegalArgumentException("token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234"));

        Response badEntity = mock(Response.class);
        when(badEntity.getStatus()).thenReturn(502);
        when(badEntity.hasEntity()).thenReturn(true);
        when(badEntity.getEntity()).thenReturn(null);
        when(badEntity.readEntity(InputStream.class)).thenThrow(new IllegalStateException("closed"));
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 202L)).thenReturn(badEntity);

        Response blankLoc = mock(Response.class);
        when(blankLoc.getStatus()).thenReturn(302);
        when(blankLoc.getHeaderString("Location")).thenReturn("   ");
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 106L)).thenReturn(blankLoc);

        Response infoResp = mock(Response.class);
        when(infoResp.getStatus()).thenReturn(102);
        when(infoResp.hasEntity()).thenReturn(false);
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 203L)).thenReturn(infoResp);

        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 100L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("missing Location");
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 106L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("missing Location");
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 101L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("unsupported URI scheme");
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 102L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("private or link-local");
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 103L, "tok"))
            .isInstanceOf(RemoteException.class);
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 99L, "ghp_1234567890abcdefghijklmnopqrstuvwxyz1234"))
            .isInstanceOf(RemoteException.class)
            .hasMessageNotContaining("ghp_1234567890");
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 104L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("HTTP 500");
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 105L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageNotContaining("ghp_1234567890");
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 202L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("HTTP 502");
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 203L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("HTTP 102");
        GitHubCoordinate defaultCoord = GitHubCoordinateMother.githubCom();
        assertThatThrownBy(() -> downloader.downloadJobLog(defaultCoord, 1L, "tok"))
            .isInstanceOf(RemoteException.class);

        server.stop(0);
        Response connRefusedRedirect = mock(Response.class);
        when(connRefusedRedirect.getStatus()).thenReturn(302);
        when(connRefusedRedirect.getHeaderString("Location")).thenReturn("http://127.0.0.1:" + port + "/closed.log");
        when(client.getJobLogs("Bearer tok", "thoweber", "dev-agent", 204L)).thenReturn(connRefusedRedirect);
        assertThatThrownBy(() -> downloader.downloadJobLog(client, coord, 204L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("signed job log");

        RemoteClientFactory mockedFactory = mock(RemoteClientFactory.class);
        when(mockedFactory.createNoRedirectGitHubRestClient(coord.apiBaseUrl())).thenReturn(client);
        GitHubJobLogDownloader delegated = new GitHubJobLogDownloader(
            mockedFactory, new RemoteEndpointValidator(), new SecretRedactionFilter()
        );
        assertThatThrownBy(() -> delegated.downloadJobLog(coord, 203L, "tok"))
            .isInstanceOf(RemoteException.class)
            .hasMessageContaining("HTTP 102");
        assertThat(new GitHubJobLogDownloader()).isNotNull();
    }
}
