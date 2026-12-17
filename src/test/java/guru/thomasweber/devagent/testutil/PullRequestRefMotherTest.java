package guru.thomasweber.devagent.testutil;

import guru.thomasweber.devagent.model.BranchName;
import guru.thomasweber.devagent.model.PullRequestRef;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PullRequestRefMotherTest {

    @Test
    @DisplayName("Given PullRequestRefMother - when creating draft and ready fixtures - then sets expected defaults")
    void givenMother_whenCreatingFixtures_thenSetsDefaults() {
        PullRequestRef draft = PullRequestRefMother.draft(10L);
        PullRequestRef ready = PullRequestRefMother.ready(11L);

        assertThat(draft.draft()).isTrue();
        assertThat(draft.baseBranch()).isEqualTo(BranchName.of("main"));
        assertThat(ready.draft()).isFalse();
        assertThat(ready.number()).isEqualTo(11L);
    }
}
