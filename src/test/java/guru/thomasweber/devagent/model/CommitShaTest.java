package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommitShaTest {

    @Test
    @DisplayName("Given valid commit sha with whitespace - when constructing CommitSha - then trims and preserves value")
    void givenValidShaWithWhitespace_whenConstructing_thenTrimsValue() {
        CommitSha sha = CommitSha.of("  abc123def456  ");

        assertThat(sha.value()).isEqualTo("abc123def456");
        assertThat(sha.toString()).isEqualTo("abc123def456");
    }

    @Test
    @DisplayName("Given blank, leading-hyphen, or traversal commit ref - when constructing CommitSha - then throws SecurityException")
    void givenUnsafeCommitRef_whenConstructing_thenThrowsSecurityException() {
        assertThatThrownBy(() -> CommitSha.of("   "))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> CommitSha.of("--upload-pack=evil"))
            .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> CommitSha.of("main..HEAD"))
            .isInstanceOf(SecurityException.class);
    }
}
