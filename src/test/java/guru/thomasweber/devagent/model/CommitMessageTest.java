package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommitMessageTest {

    @Test
    @DisplayName("Given valid commit message - when constructing CommitMessage - then trims and preserves value")
    void givenValidMessage_whenConstructing_thenTrimsAndPreservesValue() {
        CommitMessage message = CommitMessage.of("  chore: fix review comment  ");

        assertThat(message.value()).isEqualTo("chore: fix review comment");
        assertThat(message.toString()).isEqualTo("chore: fix review comment");
    }

    @Test
    @DisplayName("Given blank commit message - when constructing CommitMessage - then throws IllegalArgumentException")
    void givenBlankMessage_whenConstructing_thenThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> CommitMessage.of("   "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Commit message");
    }
}
