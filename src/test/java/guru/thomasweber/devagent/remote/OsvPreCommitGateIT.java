package guru.thomasweber.devagent.remote;

import com.sun.net.httpserver.HttpServer;
import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.workspace.PreCommitGateService;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class OsvPreCommitGateIT {

    @TempDir
    Path tempDir;

    @Inject
    PreCommitGateService preCommitGateService;

    @Inject
    DevAgentConfigLoader configLoader;

    private HttpServer server;
    private int port;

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
    @DisplayName("Given real Quarkus REST client and embedded OSV.dev server - when pom.xml introduces CVE - then blocks online and skips offline")
    void givenRealOsvRestClient_whenPomIntroducesCve_thenBlocksOnlineAndSkipsOffline() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        server.createContext("/v1/querybatch", exchange -> {
            requests.incrementAndGet();
            String response = """
                {
                  "results": [
                    {
                      "vulns": [
                        {
                          "id": "GHSA-jfh8-c2jp-5v3q",
                          "summary": "Critical Log4j vulnerability",
                          "aliases": ["CVE-2021-44228"]
                        }
                      ]
                    }
                  ]
                }
                """;
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });

        Files.writeString(tempDir.resolve("pom.xml"), "<project><modelVersion>4.0.0</modelVersion></project>");
        String diff = """
            diff --git a/pom.xml b/pom.xml
            --- a/pom.xml
            +++ b/pom.xml
            @@ -1,0 +1,5 @@
            +<dependency>
            +  <groupId>org.apache.logging.log4j</groupId>
            +  <artifactId>log4j-core</artifactId>
            +  <version>2.14.1</version>
            +</dependency>
            """;

        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              pre-commit:
                osv:
                  enabled: true
                  api-base-url: "http://127.0.0.1:%d"
            """.formatted(port));

        PreCommitGateService.PreCommitGateResult onlineResult = preCommitGateService.evaluate(
            "TASK-OSV-IT", tempDir, diff, config, false
        );
        assertThat(onlineResult.passed()).isFalse();
        assertThat(onlineResult.vulnerabilityFindings()).hasSize(1);
        assertThat(onlineResult.vulnerabilityFindings().getFirst().advisoryId()).isEqualTo("GHSA-jfh8-c2jp-5v3q");
        assertThat(requests.get()).isEqualTo(1);

        PreCommitGateService.PreCommitGateResult offlineResult = preCommitGateService.evaluate(
            "TASK-OSV-IT", tempDir, diff, config, true
        );
        assertThat(offlineResult.passed()).isTrue();
        assertThat(requests.get()).isEqualTo(1);
    }
}
