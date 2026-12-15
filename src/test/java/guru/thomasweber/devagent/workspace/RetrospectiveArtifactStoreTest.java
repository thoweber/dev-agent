package guru.thomasweber.devagent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetrospectiveArtifactStoreTest {

    @TempDir
    Path tempDir;

    private final RetrospectiveArtifactStore store = new RetrospectiveArtifactStore();

    @Test
    @DisplayName("Given null arguments - when writing or reading artifacts - then handles safely without writes")
    void givenNullArguments_whenWritingOrReading_thenHandlesSafely() {
        assertThat(store.writeLessonMarkdown(null, ".agents/lessons", "TASK-1", "# Title")).isNull();
        assertThat(store.writeLessonMarkdown(tempDir, ".agents/lessons", null, "# Title")).isNull();
        assertThat(store.writeLessonMarkdown(tempDir, ".agents/lessons", "TASK-1", null)).isNull();

        store.writeProposedLearnedRule(null, ".agents/rules/learned", "slug", "# Rule");
        store.writeProposedLearnedRule(tempDir, ".agents/rules/learned", null, "# Rule");
        store.writeProposedLearnedRule(tempDir, ".agents/rules/learned", "slug", null);

        assertThat(store.readExistingLearnedRules(null, ".agents/rules/learned")).isEmpty();
        assertThat(tempDir.resolve(".agents")).doesNotExist();
    }

    @Test
    @DisplayName("Given valid lesson and learned rule content - when written and read - then redacts secrets and reads sorted rules")
    void givenValidContent_whenWrittenAndRead_thenRedactsAndReadsBack() throws IOException {
        String rel = store.writeLessonMarkdown(
            tempDir, ".agents/lessons", "TASK-1", "Token ghp_1234567890abcdefghijklmnopqrstuvwxyz1234\n"
        );
        store.writeProposedLearnedRule(tempDir, ".agents/rules/learned", "my-rule", "---\nstatus: proposed\n---\nBody\n");

        assertThat(rel).isEqualTo(".agents/lessons/TASK-1.md");
        assertThat(Files.readString(tempDir.resolve(".agents/lessons/TASK-1.md"))).contains("***REDACTED_CREDENTIAL***");
        assertThat(store.readExistingLearnedRules(tempDir, ".agents/rules/learned")).contains("## my-rule.md");
    }

    @Test
    @DisplayName("Given destination path occupied by directory or traversal path - when accessing store - then handles IOException or rejects")
    void givenIoFailureOrTraversal_whenAccessingStore_thenHandlesSafely() throws IOException {
        Files.createDirectories(tempDir.resolve(".agents/lessons/TASK-DIR.md"));
        Files.createDirectories(tempDir.resolve(".agents/rules/learned/dir-rule.md"));

        assertThat(store.writeLessonMarkdown(tempDir, ".agents/lessons", "TASK-DIR", "# Body")).isNull();
        store.writeProposedLearnedRule(tempDir, ".agents/rules/learned", "dir-rule", "# Rule");
        assertThat(store.readExistingLearnedRules(tempDir, "../outside")).isEqualTo("No existing learned rules.");

        assertThatThrownBy(() -> store.writeLessonMarkdown(tempDir, "../outside", "TASK-1", "# Body"))
            .isInstanceOf(SecurityException.class);
    }
}
