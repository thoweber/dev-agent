package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.model.ArchitecturalRecord;
import guru.thomasweber.devagent.testutil.ArchitecturalRecordMother;
import guru.thomasweber.devagent.workspace.RepoPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdrContextRetrieverTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given matching ADRs in repository - when retrieving and formatting top ADRs - then returns ranked summary")
    void givenMatchingAdrs_whenRetrievingAndFormatting_thenReturnsRankedSummary() {
        ArchitecturalRecord adr = ArchitecturalRecordMother.adr003();
        AdrDiscoveryService discovery = mock(AdrDiscoveryService.class);
        when(discovery.discoverRecords(tempDir)).thenReturn(List.of(adr));
        Bm25Retriever bm25 = mock(Bm25Retriever.class);
        when(bm25.search("secret", 4)).thenReturn(List.of(adr));

        AdrContextRetriever retriever = new AdrContextRetriever(discovery, bm25);
        List<ArchitecturalRecord> top = retriever.retrieveTopAdrs(tempDir, "secret", 0);
        String formatted = retriever.formatAdrs(top);

        assertThat(top).containsExactly(adr);
        assertThat(formatted).contains("[ADR-003] ADR-003: Workspace Path Jail", "Status: Accepted");
    }

    @Test
    @DisplayName("Given null or empty ADR inputs - when retrieving or formatting - then handles boundary cases cleanly")
    void givenEmptyOrNullInputs_whenRetrievingOrFormatting_thenHandlesCleanly() {
        AdrDiscoveryService emptyDiscovery = mock(AdrDiscoveryService.class);
        when(emptyDiscovery.discoverRecords(tempDir)).thenReturn(List.of());
        AdrContextRetriever retriever = new AdrContextRetriever(emptyDiscovery, mock(Bm25Retriever.class));

        assertThat(retriever.retrieveTopAdrs(tempDir.resolve("missing"), "q", 2)).isEmpty();
        assertThat(retriever.retrieveTopAdrs(tempDir, "", 2)).isEmpty();
        assertThat(retriever.formatAdrs(List.of())).contains("No matching ADRs");

        AdrContextRetriever defaultRetriever = new AdrContextRetriever();
        assertThat(defaultRetriever.retrieveTopAdrs(tempDir, "missing", 1)).isEmpty();

        ArchitecturalRecord minimalAdr = ArchitecturalRecord.builder()
            .id("ADR-999")
            .title("Minimal")
            .path(RepoPath.of(tempDir.resolve("docs/adr/ADR-999.md"), tempDir))
            .status("")
            .tags(List.of())
            .summary("")
            .content("")
            .build();
        assertThat(retriever.formatAdrs(List.of(minimalAdr))).isEqualTo("- [ADR-999] Minimal");

        ArchitecturalRecord blankStatusAdr = ArchitecturalRecord.builder()
            .id("ADR-998")
            .title("BlankStatus")
            .path(RepoPath.of(tempDir.resolve("docs/adr/ADR-998.md"), tempDir))
            .status(" ")
            .tags(List.of())
            .summary("")
            .content("")
            .build();
        assertThat(retriever.formatAdrs(List.of(blankStatusAdr))).isEqualTo("- [ADR-998] BlankStatus");
    }

    @Test
    @DisplayName("Given positive maxResults override - when retrieveAndFormat invoked - then forwards explicit cap and formats")
    void givenPositiveMaxResults_whenRetrieveAndFormat_thenReturnsFormattedResult() {
        ArchitecturalRecord adr = ArchitecturalRecordMother.adr003();
        AdrDiscoveryService discovery = mock(AdrDiscoveryService.class);
        when(discovery.discoverRecords(tempDir)).thenReturn(List.of(adr));
        Bm25Retriever bm25 = mock(Bm25Retriever.class);
        when(bm25.search("jail", 2)).thenReturn(List.of(adr));

        AdrContextRetriever retriever = new AdrContextRetriever(discovery, bm25);
        String formatted = retriever.retrieveAndFormat(tempDir, "jail", 2);

        assertThat(formatted).contains("[ADR-003]");
    }
}
