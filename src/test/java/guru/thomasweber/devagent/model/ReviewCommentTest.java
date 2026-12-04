package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.testutil.ReviewThreadMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewCommentTest {

    @Test
    @DisplayName("Given ReviewComment builder - when built and copied - then exposes author and bot flag")
    void givenBuilder_whenBuilt_thenExposesFields() {
        ReviewComment comment = ReviewThreadMother.botComment("RC-10", "Nitpick");
        ReviewComment edited = comment.toBuilder().body("Updated").build();

        assertThat(comment.botAuthor()).isTrue();
        assertThat(comment.authorLogin()).isEqualTo("coderabbitai[bot]");
        assertThat(edited.body()).isEqualTo("Updated");
    }
}
