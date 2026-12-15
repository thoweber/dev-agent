package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.DependencyCoordinate;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.VulnerabilityFinding;
import jakarta.enterprise.inject.Instance;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PreCommitGateServiceTest {

    @TempDir
    Path worktreeDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given diff with leaked secret - when PreCommitGateService evaluates - then blocks commit and emits scrubbed DiagnosticEvent")
    void givenSecretInDiff_whenEvaluated_thenBlocksWithoutRawSecret() {
        PreCommitSecretScanner scanner = new PreCommitSecretScanner(new SecretRedactionFilter());
        BackendBuildService buildService = mock(BackendBuildService.class);
        DependencyVulnerabilityPort vulnPort = mock(DependencyVulnerabilityPort.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());
        List<DiagnosticEvent> diagnostics = new ArrayList<>();
        uiPublisher.registerSink(event -> {
            if (event instanceof DiagnosticEvent de) {
                diagnostics.add(de);
            }
        });

        PreCommitGateService gate = new PreCommitGateService(scanner, buildService, instanceOf(vulnPort), uiPublisher);
        DevAgentConfig config = configLoader.loadFromYaml("");
        String secret = "ghp_1234567890abcdefghijklmnopqrstuvwxyz1234";
        String diff = """
            diff --git a/src/App.java b/src/App.java
            +++ b/src/App.java
            +String t = "%s";
            """.formatted(secret);

        PreCommitGateService.PreCommitGateResult result = gate.evaluate("TASK-1", worktreeDir, diff, config, false);

        assertThat(result.passed()).isFalse();
        assertThat(result.secretFindings()).hasSize(1);
        assertThat(result.summary()).doesNotContain(secret);
        assertThat(diagnostics).isNotEmpty();
        assertThat(diagnostics.getFirst().message()).doesNotContain(secret);
        verifyNoInteractions(vulnPort);
    }

    @Test
    @DisplayName("Given pom.xml dependency diff with OSV advisory - when online vs offline - then blocks online and skips offline")
    void givenPomDiffWithVulnerability_whenEvaluated_thenBlocksOnlineAndSkipsOffline() {
        PreCommitSecretScanner scanner = new PreCommitSecretScanner(new SecretRedactionFilter());
        BackendBuildService buildService = mock(BackendBuildService.class);
        DependencyVulnerabilityPort vulnPort = mock(DependencyVulnerabilityPort.class);
        UiEventPublisher uiPublisher = new UiEventPublisher(null, new SecretRedactionFilter());

        List<DependencyCoordinate> coords = List.of(new DependencyCoordinate("Maven", "org.example:vuln", "1.0.0"));
        when(buildService.extractChangedDependencies(eq(worktreeDir), any())).thenReturn(coords);
        when(vulnPort.auditDependencies(eq(coords), any(), eq(false)))
            .thenReturn(List.of(VulnerabilityFinding.builder()
                .dependencyName("org.example:vuln")
                .version("1.0.0")
                .advisoryId("GHSA-1234")
                .summary("Critical flaw")
                .build()));
        when(vulnPort.auditDependencies(eq(coords), any(), eq(true))).thenReturn(List.of());

        PreCommitGateService gate = new PreCommitGateService(scanner, buildService, instanceOf(vulnPort), uiPublisher);
        DevAgentConfig config = configLoader.loadFromYaml("");
        String diff = """
            diff --git a/pom.xml b/pom.xml
            +++ b/pom.xml
            +<dependency><groupId>org.example</groupId><artifactId>vuln</artifactId><version>1.0.0</version></dependency>
            """;

        PreCommitGateService.PreCommitGateResult onlineResult = gate.evaluate("TASK-1", worktreeDir, diff, config, false);
        assertThat(onlineResult.passed()).isFalse();
        assertThat(onlineResult.vulnerabilityFindings()).hasSize(1);

        PreCommitGateService.PreCommitGateResult offlineResult = gate.evaluate("TASK-1", worktreeDir, diff, config, true);
        assertThat(offlineResult.passed()).isTrue();

        assertThat(gate.evaluate("TASK-1", worktreeDir, "   ", config, false).passed()).isTrue();
        assertThat(gate.evaluate("TASK-1", worktreeDir, null, config, false).passed()).isTrue();

        DevAgentConfig disabledAll = configLoader.loadFromYaml("""
            agent:
              pre-commit:
                secret-scan:
                  enabled: false
                osv:
                  enabled: false
            """);
        assertThat(gate.evaluate("TASK-1", worktreeDir, diff, disabledAll, false).passed()).isTrue();

        when(vulnPort.auditDependencies(eq(coords), any(), eq(false))).thenThrow(new IllegalStateException("network down"));
        assertThat(gate.evaluate("TASK-1", worktreeDir, diff, config, false).passed()).isTrue();

        DevAgentConfig failClosedOsv = configLoader.loadFromYaml("""
            agent:
              pre-commit:
                osv:
                  fail-on-network-error: true
            """);
        assertThatThrownBy(() -> gate.evaluate("TASK-1", worktreeDir, diff, failClosedOsv, false))
            .isInstanceOf(IllegalStateException.class);

        // Clean diff with no extracted dependencies, null config, and unsatisfied Instance/null buildService
        when(buildService.extractChangedDependencies(eq(worktreeDir), any())).thenReturn(List.of());
        assertThat(gate.evaluate("TASK-1", worktreeDir, diff, null, false).passed()).isTrue();

        @SuppressWarnings("unchecked")
        Instance<DependencyVulnerabilityPort> unsatisfied = mock(Instance.class);
        when(unsatisfied.isUnsatisfied()).thenReturn(true);
        PreCommitGateService gateWithoutPort = new PreCommitGateService(scanner, null, unsatisfied, uiPublisher);
        assertThat(gateWithoutPort.evaluate("TASK-1", worktreeDir, diff, config, false).passed()).isTrue();

        PreCommitGateService gateWithUnsatisfiedOnly = new PreCommitGateService(scanner, buildService, unsatisfied, uiPublisher);
        assertThat(gateWithUnsatisfiedOnly.evaluate("TASK-1", worktreeDir, diff, config, false).passed()).isTrue();
    }

    @SuppressWarnings("unchecked")
    private static Instance<DependencyVulnerabilityPort> instanceOf(DependencyVulnerabilityPort port) {
        Instance<DependencyVulnerabilityPort> instance = mock(Instance.class);
        when(instance.isUnsatisfied()).thenReturn(false);
        when(instance.stream()).thenAnswer(_ -> Stream.of(port));
        when(instance.get()).thenReturn(port);
        return instance;
    }
}
