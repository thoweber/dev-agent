package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.testutil.PullRequestRefMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PullRequestRefTest {

    @Test
    @DisplayName("Given draft PullRequestRef - when promoted via toBuilder - then toggles draft flag")
    void givenDraftPullRequest_whenPromoted_thenUpdatesDraftFlag() {
        PullRequestRef draft = PullRequestRefMother.draft(42L);
        PullRequestRef ready = draft.toBuilder().draft(false).build();

        assertThat(draft.draft()).isTrue();
        assertThat(ready.draft()).isFalse();
        assertThat(ready.number()).isEqualTo(42L);
        assertThat(ready.nodeId()).isEqualTo("PR_kwDO42");
    }
}
