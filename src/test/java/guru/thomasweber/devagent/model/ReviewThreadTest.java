package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.testutil.ReviewThreadMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReviewThreadTest {

    @Test
    @DisplayName("Given mutable or null comments - when ReviewThread built - then defensively copies comments")
    void givenMutableOrNullComments_whenBuilt_thenDefensivelyCopies() {
        ReviewComment comment = ReviewThreadMother.botComment("RC-1", "Check edge case");
        List<ReviewComment> mutable = new ArrayList<>(List.of(comment));

        ReviewThread thread = ReviewThreadMother.builder("PRRT-1")
            .comments(mutable)
            .build();
        mutable.clear();

        assertThat(thread.comments()).containsExactly(comment);
        assertThat(ReviewThread.builder().threadId("PRRT-2").build().comments()).isEmpty();
        assertThat(thread.toBuilder().resolved(true).build().resolved()).isTrue();
    }
}
