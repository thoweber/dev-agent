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

    private static final String POM_DIFF = """
        diff --git a/pom.xml b/pom.xml
        +++ b/pom.xml
        +<dependency><groupId>org.example</groupId><artifactId>vuln</artifactId><version>1.0.0</version></dependency>
        """;

    private static final List<DependencyCoordinate> VULN_COORDS = List.of(
        new DependencyCoordinate("Maven", "org.example:vuln", "1.0.0")
    );

    @Test
    @DisplayName("Given pom.xml dependency diff with OSV advisory online - when evaluated - then blocks commit")
    void givenPomDiffWithVulnerabilityOnline_whenEvaluated_thenBlocks() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        DependencyVulnerabilityPort vulnPort = mock(DependencyVulnerabilityPort.class);
        when(buildService.extractChangedDependencies(eq(worktreeDir), any())).thenReturn(VULN_COORDS);
        when(vulnPort.auditDependencies(eq(VULN_COORDS), any(), eq(false)))
            .thenReturn(List.of(VulnerabilityFinding.builder()
                .dependencyName("org.example:vuln")
                .version("1.0.0")
                .advisoryId("GHSA-1234")
                .summary("Critical flaw")
                .build()));

        PreCommitGateService gate = newGate(buildService, instanceOf(vulnPort));
        PreCommitGateService.PreCommitGateResult result = gate.evaluate(
            "TASK-1", worktreeDir, POM_DIFF, configLoader.loadFromYaml(""), false
        );

        assertThat(result.passed()).isFalse();
        assertThat(result.vulnerabilityFindings()).hasSize(1);
    }

    @Test
    @DisplayName("Given pom.xml dependency diff in offline mode - when evaluated - then skips remote OSV check")
    void givenPomDiffInOfflineMode_whenEvaluated_thenSkipsOsv() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        DependencyVulnerabilityPort vulnPort = mock(DependencyVulnerabilityPort.class);
        when(buildService.extractChangedDependencies(eq(worktreeDir), any())).thenReturn(VULN_COORDS);
        when(vulnPort.auditDependencies(eq(VULN_COORDS), any(), eq(true))).thenReturn(List.of());

        PreCommitGateService gate = newGate(buildService, instanceOf(vulnPort));
        PreCommitGateService.PreCommitGateResult result = gate.evaluate(
            "TASK-1", worktreeDir, POM_DIFF, configLoader.loadFromYaml(""), true
        );

        assertThat(result.passed()).isTrue();
    }

    @Test
    @DisplayName("Given blank or null diff - when evaluated - then passes immediately")
    void givenBlankOrNullDiff_whenEvaluated_thenPasses() {
        PreCommitGateService gate = newGate(mock(BackendBuildService.class), instanceOf(mock(DependencyVulnerabilityPort.class)));
        DevAgentConfig config = configLoader.loadFromYaml("");

        assertThat(gate.evaluate("TASK-1", worktreeDir, "   ", config, false).passed()).isTrue();
        assertThat(gate.evaluate("TASK-1", worktreeDir, null, config, false).passed()).isTrue();
    }

    @Test
    @DisplayName("Given secret scan and OSV disabled in config - when evaluated - then passes")
    void givenAllChecksDisabled_whenEvaluated_thenPasses() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        DependencyVulnerabilityPort vulnPort = mock(DependencyVulnerabilityPort.class);
        PreCommitGateService gate = newGate(buildService, instanceOf(vulnPort));
        DevAgentConfig disabledAll = configLoader.loadFromYaml("""
            agent:
              pre-commit:
                secret-scan:
                  enabled: false
                osv:
                  enabled: false
            """);

        assertThat(gate.evaluate("TASK-1", worktreeDir, POM_DIFF, disabledAll, false).passed()).isTrue();
        verifyNoInteractions(buildService, vulnPort);
    }

    @Test
    @DisplayName("Given OSV network failure with default fail-open policy - when evaluated - then passes")
    void givenOsvNetworkFailureFailOpen_whenEvaluated_thenPasses() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        DependencyVulnerabilityPort vulnPort = mock(DependencyVulnerabilityPort.class);
        when(buildService.extractChangedDependencies(eq(worktreeDir), any())).thenReturn(VULN_COORDS);
        when(vulnPort.auditDependencies(eq(VULN_COORDS), any(), eq(false)))
            .thenThrow(new IllegalStateException("network down"));

        PreCommitGateService gate = newGate(buildService, instanceOf(vulnPort));
        assertThat(gate.evaluate("TASK-1", worktreeDir, POM_DIFF, configLoader.loadFromYaml(""), false).passed()).isTrue();
    }

    @Test
    @DisplayName("Given OSV network failure with fail-closed policy - when evaluated - then rethrows exception")
    void givenOsvNetworkFailureFailClosed_whenEvaluated_thenRethrows() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        DependencyVulnerabilityPort vulnPort = mock(DependencyVulnerabilityPort.class);
        when(buildService.extractChangedDependencies(eq(worktreeDir), any())).thenReturn(VULN_COORDS);
        when(vulnPort.auditDependencies(eq(VULN_COORDS), any(), eq(false)))
            .thenThrow(new IllegalStateException("network down"));

        PreCommitGateService gate = newGate(buildService, instanceOf(vulnPort));
        DevAgentConfig failClosedOsv = configLoader.loadFromYaml("""
            agent:
              pre-commit:
                osv:
                  fail-on-network-error: true
            """);

        assertThatThrownBy(() -> gate.evaluate("TASK-1", worktreeDir, POM_DIFF, failClosedOsv, false))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Given empty dependencies or missing build/port beans - when evaluated - then passes safely")
    void givenEmptyDepsOrMissingBeans_whenEvaluated_thenPassesSafely() {
        BackendBuildService buildService = mock(BackendBuildService.class);
        when(buildService.extractChangedDependencies(eq(worktreeDir), any())).thenReturn(List.of());
        DevAgentConfig config = configLoader.loadFromYaml("");

        PreCommitGateService gateWithPort = newGate(buildService, instanceOf(mock(DependencyVulnerabilityPort.class)));
        assertThat(gateWithPort.evaluate("TASK-1", worktreeDir, POM_DIFF, null, false).passed()).isTrue();

        @SuppressWarnings("unchecked")
        Instance<DependencyVulnerabilityPort> unsatisfied = mock(Instance.class);
        when(unsatisfied.isUnsatisfied()).thenReturn(true);
        PreCommitGateService gateWithoutPort = newGate(null, unsatisfied);
        assertThat(gateWithoutPort.evaluate("TASK-1", worktreeDir, POM_DIFF, config, false).passed()).isTrue();

        PreCommitGateService gateWithUnsatisfiedOnly = newGate(buildService, unsatisfied);
        assertThat(gateWithUnsatisfiedOnly.evaluate("TASK-1", worktreeDir, POM_DIFF, config, false).passed()).isTrue();
    }

    private static PreCommitGateService newGate(
        BackendBuildService buildService,
        Instance<DependencyVulnerabilityPort> vulnPortInstance
    ) {
        return new PreCommitGateService(
            new PreCommitSecretScanner(new SecretRedactionFilter()),
            buildService,
            vulnPortInstance,
            new UiEventPublisher(null, new SecretRedactionFilter())
        );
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
