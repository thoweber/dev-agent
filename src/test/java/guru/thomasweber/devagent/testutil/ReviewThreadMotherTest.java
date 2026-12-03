package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.ReviewThread;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewThreadMotherTest {

    @Test
    @DisplayName("Given ReviewThreadMother - when creating bot and human threads - then flags bot authorship accurately")
    void givenMother_whenCreatingThreads_thenFlagsBotAuthorship() {
        ReviewThread botOnly = ReviewThreadMother.unresolvedCodeRabbit("PRRT-1", "src/A.java", "Fix NPE");
        ReviewThread human = ReviewThreadMother.humanOverride("PRRT-2", "alice");

        assertThat(botOnly.comments()).singleElement().satisfies(c -> assertThat(c.botAuthor()).isTrue());
        assertThat(human.comments()).hasSize(2);
        assertThat(human.comments().getLast().botAuthor()).isFalse();
        assertThat(human.comments().getLast().authorLogin()).isEqualTo("alice");
    }
}
