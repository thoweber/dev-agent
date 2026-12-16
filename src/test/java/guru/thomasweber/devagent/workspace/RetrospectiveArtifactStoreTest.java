package guru.thomasweber.devagent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetrospectiveArtifactStoreTest {

    @TempDir
    Path tempDir;

    private final RetrospectiveArtifactStore store = new RetrospectiveArtifactStore();

    @Test
    @DisplayName("Given null arguments - when writing or reading artifacts - then fails fast with NullPointerException")
    void givenNullArguments_whenWritingOrReading_thenHandlesSafely() {
        assertThatThrownBy(() -> store.writeLessonMarkdown(null, ".agents/lessons", "TASK-1", "# Title"))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> store.writeLessonMarkdown(tempDir, ".agents/lessons", null, "# Title"))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> store.writeLessonMarkdown(tempDir, ".agents/lessons", "TASK-1", null))
            .isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> store.writeProposedLearnedRule(null, ".agents/rules/learned", "slug", "# Rule"))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> store.writeProposedLearnedRule(tempDir, ".agents/rules/learned", null, "# Rule"))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> store.writeProposedLearnedRule(tempDir, ".agents/rules/learned", "slug", null))
            .isInstanceOf(NullPointerException.class);

        assertThatThrownBy(() -> store.readExistingLearnedRules(null, ".agents/rules/learned"))
            .isInstanceOf(NullPointerException.class);
        assertThat(tempDir.resolve(".agents")).doesNotExist();
    }

    @Test
    @DisplayName("Given valid lesson and learned rule content - when written and read - then redacts secrets and reads sorted rules")
    void givenValidContent_whenWrittenAndRead_thenRedactsAndReadsBack() throws IOException {
        Optional<String> rel = store.writeLessonMarkdown(
            tempDir, ".agents/lessons", "TASK-1", "Token ghp_1234567890abcdefghijklmnopqrstuvwxyz1234\n"
        );
        store.writeProposedLearnedRule(tempDir, ".agents/rules/learned", "my-rule", "---\nstatus: proposed\n---\nBody\n");
        Files.writeString(tempDir.resolve(".agents/rules/learned/ignored.txt"), "ignored");

        assertThat(rel).contains(".agents/lessons/TASK-1.md");
        assertThat(Files.readString(tempDir.resolve(".agents/lessons/TASK-1.md"))).contains("***REDACTED_CREDENTIAL***");
        assertThat(store.readExistingLearnedRules(tempDir, ".agents/rules/learned"))
            .contains("## my-rule.md")
            .doesNotContain("ignored.txt");
    }

    @Test
    @DisplayName("Given destination path occupied by directory or traversal path - when accessing store - then handles IOException or rejects")
    void givenIoFailureOrTraversal_whenAccessingStore_thenHandlesSafely() throws IOException {
        Files.createDirectories(tempDir.resolve(".agents/lessons/TASK-DIR.md"));
        Files.createDirectories(tempDir.resolve(".agents/rules/learned/dir-rule.md"));

        assertThat(store.writeLessonMarkdown(tempDir, ".agents/lessons", "TASK-DIR", "# Body")).isEmpty();
        store.writeProposedLearnedRule(tempDir, ".agents/rules/learned", "dir-rule", "# Rule");
        assertThat(store.readExistingLearnedRules(tempDir, "../outside")).isEqualTo("No existing learned rules.");

        assertThatThrownBy(() -> store.writeLessonMarkdown(tempDir, "../outside", "TASK-1", "# Body"))
            .isInstanceOf(SecurityException.class);
    }
}
