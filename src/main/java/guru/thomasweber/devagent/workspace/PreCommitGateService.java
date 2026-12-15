package guru.thomasweber.devagent.workspace;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.DependencyCoordinate;
import guru.thomasweber.devagent.model.DiagnosticEvent;
import guru.thomasweber.devagent.model.DiagnosticLevel;
import guru.thomasweber.devagent.model.SecretScanFinding;
import guru.thomasweber.devagent.model.VulnerabilityFinding;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import lombok.Builder;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

/**
 * Orchestrates deterministic in-process pre-commit secret scanning and OSV.dev dependency auditing (ADR-018).
 */
@ApplicationScoped
@RegisterForReflection
public class PreCommitGateService {

    private static final String PHASE_PRE_COMMIT = "PRE_COMMIT";

    private final PreCommitSecretScanner secretScanner;
    private final BackendBuildService buildService;
    private final Instance<DependencyVulnerabilityPort> vulnerabilityPorts;
    private final UiEventPublisher uiEventPublisher;

    @Inject
    public PreCommitGateService(
        PreCommitSecretScanner secretScanner,
        BackendBuildService buildService,
        Instance<DependencyVulnerabilityPort> vulnerabilityPorts,
        UiEventPublisher uiEventPublisher
    ) {
        this.secretScanner = Objects.requireNonNullElseGet(secretScanner, PreCommitSecretScanner::new);
        this.buildService = buildService;
        this.vulnerabilityPorts = vulnerabilityPorts;
        this.uiEventPublisher = Objects.requireNonNullElseGet(uiEventPublisher, UiEventPublisher::new);
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record PreCommitGateResult(
        boolean passed,
        List<SecretScanFinding> secretFindings,
        List<VulnerabilityFinding> vulnerabilityFindings,
        String summary
    ) {
        public PreCommitGateResult {
            secretFindings = List.copyOf(Objects.requireNonNullElse(secretFindings, List.of()));
            vulnerabilityFindings = List.copyOf(Objects.requireNonNullElse(vulnerabilityFindings, List.of()));
        }
    }

    public PreCommitGateResult evaluate(
        String taskId,
        Path worktreePath,
        String unifiedDiff,
        DevAgentConfig config,
        boolean offline
    ) {
        if (isNull(unifiedDiff) || unifiedDiff.isBlank()) {
            return PreCommitGateResult.builder()
                .passed(true)
                .summary("Pre-commit gate passed (empty diff)")
                .build();
        }
        DevAgentConfig.PreCommitConfig preCommitConfig = nonNull(config) ? config.preCommit() : null;

        if (isNull(preCommitConfig) || preCommitConfig.secretScan().enabled()) {
            List<SecretScanFinding> secrets = secretScanner.scanDiff(unifiedDiff);
            if (!secrets.isEmpty()) {
                String msg = "Pre-commit gate blocked commit: " + secrets.size()
                    + " secret/high-entropy finding(s) detected in " + secrets.getFirst().filePath();
                emitDiagnostic(taskId, DiagnosticLevel.ERROR, msg);
                return PreCommitGateResult.builder()
                    .passed(false)
                    .secretFindings(secrets)
                    .summary(msg)
                    .build();
            }
        }

        List<VulnerabilityFinding> vulnerabilities = auditDependencies(taskId, worktreePath, unifiedDiff, preCommitConfig, offline);
        if (!vulnerabilities.isEmpty()) {
            VulnerabilityFinding first = vulnerabilities.getFirst();
            String msg = "Pre-commit gate blocked commit: " + vulnerabilities.size()
                + " dependency vulnerability finding(s), including "
                + first.advisoryId() + " in " + first.dependencyName() + ":" + first.version();
            emitDiagnostic(taskId, DiagnosticLevel.ERROR, msg);
            return PreCommitGateResult.builder()
                .passed(false)
                .vulnerabilityFindings(vulnerabilities)
                .summary(msg)
                .build();
        }

        emitDiagnostic(taskId, DiagnosticLevel.INFO, "Zero-binary pre-commit security gate passed.");
        return PreCommitGateResult.builder()
            .passed(true)
            .summary("Pre-commit gate passed")
            .build();
    }

    private List<VulnerabilityFinding> auditDependencies(
        String taskId,
        Path worktreePath,
        String unifiedDiff,
        DevAgentConfig.PreCommitConfig preCommitConfig,
        boolean offline
    ) {
        if (offline || isNull(buildService) || isNull(vulnerabilityPorts) || vulnerabilityPorts.isUnsatisfied()) {
            return List.of();
        }
        if (nonNull(preCommitConfig) && !preCommitConfig.osv().enabled()) {
            return List.of();
        }
        List<DependencyCoordinate> coords = buildService.extractChangedDependencies(worktreePath, unifiedDiff);
        if (coords.isEmpty()) {
            return List.of();
        }
        try {
            DependencyVulnerabilityPort port = vulnerabilityPorts.get();
            return port.auditDependencies(coords, preCommitConfig, offline);
        } catch (RuntimeException e) {
            if (nonNull(preCommitConfig) && preCommitConfig.osv().failOnNetworkError()) {
                throw e;
            }
            emitDiagnostic(taskId, DiagnosticLevel.WARN, "OSV.dev audit skipped due to transport error: " + e.getMessage());
            return List.of();
        }
    }

    private void emitDiagnostic(String taskId, DiagnosticLevel level, String message) {
        uiEventPublisher.publish(DiagnosticEvent.builder()
            .taskId(taskId)
            .phase(PHASE_PRE_COMMIT)
            .level(level)
            .message(message)
            .timestamp(Instant.now())
            .build());
    }
}
