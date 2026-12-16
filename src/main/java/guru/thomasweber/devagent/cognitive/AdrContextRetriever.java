package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;
import java.util.List;


/**
 * Cognitive layer service retrieving top matching Architecture Decision Records (ADRs)
 * via BM25 lexical search and formatting them for prompt guidance (ADR-005, ADR-015).
 */
@ApplicationScoped
@RegisterForReflection
public class AdrContextRetriever {

    private static final int DEFAULT_MAX_RESULTS = 4;

    private final AdrDiscoveryService adrDiscoveryService;
    private final Bm25Retriever bm25Retriever;

    @Inject
    public AdrContextRetriever(AdrDiscoveryService adrDiscoveryService, Bm25Retriever bm25Retriever) {
        this.adrDiscoveryService = adrDiscoveryService;
        this.bm25Retriever = bm25Retriever;
    }

    public AdrContextRetriever() {
        this(new AdrDiscoveryService(new WorkspaceContextResolver()), new Bm25Retriever());
    }

    public List<ArchitecturalRecord> retrieveTopAdrs(Path repoRoot, String queryText, int maxResults) {
        List<ArchitecturalRecord> discovered = adrDiscoveryService.discoverRecords(repoRoot);
        if (discovered.isEmpty()) {
            return List.of();
        }
        int effectiveMax = DEFAULT_MAX_RESULTS;
        if (maxResults > 0) {
            effectiveMax = maxResults;
        }
        bm25Retriever.index(discovered);
        return bm25Retriever.search(queryText, effectiveMax);
    }

    public String retrieveAndFormat(Path repoRoot, String queryText, int maxResults) {
        return formatAdrs(retrieveTopAdrs(repoRoot, queryText, maxResults));
    }

    public String formatAdrs(List<ArchitecturalRecord> records) {
        if (records.isEmpty()) {
            return "No matching ADRs retrieved.";
        }
        StringBuilder sb = new StringBuilder();
        for (ArchitecturalRecord adr : records) {
            sb.append("- [").append(adr.id()).append("] ").append(adr.title());
            if (!adr.status().isBlank()) {
                sb.append(" (Status: ").append(adr.status()).append(")");
            }
            sb.append('\n');
            if (!adr.summary().isBlank()) {
                sb.append("  Summary: ").append(adr.summary().strip()).append('\n');
            }
        }
        return sb.toString().stripTrailing();
    }
}
