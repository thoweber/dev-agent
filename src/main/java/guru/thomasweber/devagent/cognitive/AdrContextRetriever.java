package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.workspace.WorkspaceContextResolver;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import static java.util.Objects.isNull;
import static java.util.Objects.nonNull;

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
        this.adrDiscoveryService = Objects.requireNonNullElseGet(
            adrDiscoveryService,
            () -> new AdrDiscoveryService(new WorkspaceContextResolver())
        );
        this.bm25Retriever = Objects.requireNonNullElseGet(bm25Retriever, Bm25Retriever::new);
    }

    public AdrContextRetriever() {
        this(new AdrDiscoveryService(new WorkspaceContextResolver()), new Bm25Retriever());
    }

    public List<ArchitecturalRecord> retrieveTopAdrs(Path repoRoot, String queryText, int maxResults) {
        if (isNull(repoRoot)) {
            return List.of();
        }
        List<ArchitecturalRecord> discovered = adrDiscoveryService.discoverRecords(repoRoot);
        if (discovered.isEmpty()) {
            return List.of();
        }
        int effectiveMax = DEFAULT_MAX_RESULTS;
        if (maxResults > 0) {
            effectiveMax = maxResults;
        }
        bm25Retriever.index(discovered);
        return bm25Retriever.search(Objects.requireNonNullElse(queryText, ""), effectiveMax);
    }

    public String retrieveAndFormat(Path repoRoot, String queryText, int maxResults) {
        return formatAdrs(retrieveTopAdrs(repoRoot, queryText, maxResults));
    }

    public String formatAdrs(List<ArchitecturalRecord> records) {
        if (isNull(records) || records.isEmpty()) {
            return "No matching ADRs retrieved.";
        }
        StringBuilder sb = new StringBuilder();
        for (ArchitecturalRecord record : records) {
            sb.append("- [").append(record.id()).append("] ").append(record.title());
            if (nonNull(record.status()) && !record.status().isBlank()) {
                sb.append(" (Status: ").append(record.status()).append(")");
            }
            sb.append('\n');
            if (nonNull(record.summary()) && !record.summary().isBlank()) {
                sb.append("  Summary: ").append(record.summary().strip()).append('\n');
            }
        }
        return sb.toString().stripTrailing();
    }
}
