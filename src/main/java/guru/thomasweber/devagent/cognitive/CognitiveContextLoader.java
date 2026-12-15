package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.spi.framework.BackendFrameworkConvention;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import guru.thomasweber.devagent.workspace.WorkspaceRulesLoader;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import lombok.Builder;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static java.util.Objects.nonNull;

/**
 * Loads workspace rules, top BM25 ADRs, and active Axis 2 framework conventions
 * into a cohesive cognitive context payload (ADR-001, ADR-002, ADR-005).
 */
@ApplicationScoped
@RegisterForReflection
public class CognitiveContextLoader {

    private static final int DEFAULT_MAX_ADRS = 4;

    private final WorkspaceRulesLoader rulesLoader;
    private final AdrContextRetriever adrRetriever;
    private final WorkspaceContextResolver contextResolver;

    @Inject
    public CognitiveContextLoader(
        WorkspaceRulesLoader rulesLoader,
        AdrContextRetriever adrRetriever,
        WorkspaceContextResolver contextResolver
    ) {
        this.rulesLoader = Objects.requireNonNullElseGet(rulesLoader, WorkspaceRulesLoader::new);
        this.adrRetriever = Objects.requireNonNullElseGet(adrRetriever, AdrContextRetriever::new);
        this.contextResolver = Objects.requireNonNullElseGet(contextResolver, WorkspaceContextResolver::new);
    }

    public CognitiveContextLoader() {
        this(new WorkspaceRulesLoader(), new AdrContextRetriever(), new WorkspaceContextResolver());
    }

    @RegisterForReflection
    @Builder(toBuilder = true)
    public record CognitiveContext(
        String rulesContext,
        List<ArchitecturalRecord> adrs,
        String formattedAdrs,
        String frameworkGuidance
    ) {
        public CognitiveContext {
            adrs = List.copyOf(Objects.requireNonNullElse(adrs, List.of()));
        }
    }

    public CognitiveContext load(Path repoRoot, Path executionRoot, String queryText, DevAgentConfig config) {
        String rules = rulesLoader.loadRulesContext(repoRoot);
        int maxAdrs = DEFAULT_MAX_ADRS;
        if (nonNull(config) && nonNull(config.knowledge()) && nonNull(config.knowledge().retrieval())) {
            maxAdrs = Math.max(1, config.knowledge().retrieval().maxAdrsPerPrompt());
        }
        Path adrRoot = Objects.requireNonNullElse(executionRoot, repoRoot);
        List<ArchitecturalRecord> adrs = adrRetriever.retrieveTopAdrs(adrRoot, queryText, maxAdrs);
        String formattedAdrs = adrRetriever.formatAdrs(adrs);
        String frameworkGuidance = resolveFrameworkGuidance(adrRoot);
        return CognitiveContext.builder()
            .rulesContext(Objects.requireNonNullElse(rules, ""))
            .adrs(adrs)
            .formattedAdrs(Objects.requireNonNullElse(formattedAdrs, ""))
            .frameworkGuidance(frameworkGuidance)
            .build();
    }

    private String resolveFrameworkGuidance(Path root) {
        Optional<BackendFrameworkConvention> conventionOpt = contextResolver.resolveBackendFrameworkConvention(root);
        if (conventionOpt.isEmpty()) {
            return "";
        }
        BackendFrameworkConvention convention = conventionOpt.get();
        StringBuilder sb = new StringBuilder();
        sb.append("Framework: ").append(convention.getFrameworkName()).append('\n');
        sb.append(convention.getPersonaInstructions()).append('\n');
        for (String invariant : convention.getBaselineInvariants()) {
            sb.append("- ").append(invariant).append('\n');
        }
        return sb.toString().stripTrailing();
    }
}
