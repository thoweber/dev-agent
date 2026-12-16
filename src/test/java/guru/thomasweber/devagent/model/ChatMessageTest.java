package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ChatMessageTest {

    @Test
    @DisplayName("Given ChatMessage.EMPTY - when checking value - then returns empty string")
    void givenEmptyConstant_whenCheckingValue_thenReturnsEmptyString() {
        assertThat(ChatMessage.EMPTY.value()).isEmpty();
        assertThat(ChatMessage.EMPTY.isBlank()).isTrue();
    }

    @Test
    @DisplayName("Given message text - when wrapping in ChatMessage - then preserves text and toString")
    void givenMessageText_whenWrapping_thenPreservesText() {
        ChatMessage msg = ChatMessage.of("Build verified");

        assertThat(msg.value()).isEqualTo("Build verified");
        assertThat(msg.isBlank()).isFalse();
        assertThat(msg.toString()).isEqualTo("Build verified");
    }
}
