package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.config.DevAgentConfig;
import guru.thomasweber.devagent.config.DevAgentConfigLoader;
import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.spi.framework.QuarkusConvention;
import guru.thomasweber.devagent.testutil.ArchitecturalRecordMother;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import guru.thomasweber.devagent.workspace.WorkspaceRulesLoader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CognitiveContextLoaderTest {

    @TempDir
    Path tempDir;

    private final DevAgentConfigLoader configLoader = new DevAgentConfigLoader();

    @Test
    @DisplayName("Given rules, ADRs, and active QuarkusConvention - when load called - then formats complete CognitiveContext")
    void givenAllSources_whenLoad_thenFormatsContext() {
        WorkspaceRulesLoader rulesLoader = mock(WorkspaceRulesLoader.class);
        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);

        List<ArchitecturalRecord> adrs = List.of(ArchitecturalRecordMother.adr001());
        when(rulesLoader.loadRulesContext(tempDir)).thenReturn("Always use AssertJ");
        when(adrRetriever.retrieveTopAdrs(tempDir, "Add health endpoint", 6)).thenReturn(adrs);
        when(adrRetriever.formatAdrs(adrs)).thenReturn("- [ADR-001] Native CLI");
        when(contextResolver.resolveBackendFrameworkConvention(tempDir)).thenReturn(Optional.of(new QuarkusConvention()));

        DevAgentConfig config = configLoader.loadFromYaml("""
            agent:
              knowledge:
                retrieval:
                  max-adrs-per-prompt: 6
            """);
        CognitiveContextLoader loader = new CognitiveContextLoader(rulesLoader, adrRetriever, contextResolver);

        CognitiveContextLoader.CognitiveContext ctx = loader.load(tempDir, null, "Add health endpoint", config);

        assertThat(ctx.rulesContext()).isEqualTo("Always use AssertJ");
        assertThat(ctx.adrs()).hasSize(1);
        assertThat(ctx.formattedAdrs()).isEqualTo("- [ADR-001] Native CLI");
        assertThat(ctx.frameworkGuidance()).contains("Framework: Quarkus", "@ApplicationScoped", "@Blocking");
    }

    @Test
    @DisplayName("Given no framework convention and null config - when load called - then falls back gracefully")
    void givenNoFrameworkAndNullConfig_whenLoad_thenFallsBackGracefully() {
        WorkspaceRulesLoader rulesLoader = mock(WorkspaceRulesLoader.class);
        AdrContextRetriever adrRetriever = mock(AdrContextRetriever.class);
        WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
        Path worktreeDir = tempDir.resolve("wt");

        when(rulesLoader.loadRulesContext(tempDir)).thenReturn(null);
        when(adrRetriever.retrieveTopAdrs(worktreeDir, "story", 4)).thenReturn(List.of());
        when(adrRetriever.formatAdrs(List.of())).thenReturn(null);
        when(contextResolver.resolveBackendFrameworkConvention(worktreeDir)).thenReturn(Optional.empty());

        CognitiveContextLoader loader = new CognitiveContextLoader(rulesLoader, adrRetriever, contextResolver);
        CognitiveContextLoader.CognitiveContext ctx = loader.load(tempDir, worktreeDir, "story", null);

        assertThat(ctx.rulesContext()).isEmpty();
        assertThat(ctx.formattedAdrs()).isEmpty();
        assertThat(ctx.frameworkGuidance()).isEmpty();
        assertThat(new CognitiveContextLoader()).isNotNull();
    }
}
