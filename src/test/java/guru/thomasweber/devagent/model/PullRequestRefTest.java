package guru.thomasweber.devagent.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PullRequestRefTest {

    @Test
    @DisplayName("Given PullRequestRef builder - when built with BranchName values - then preserves typed branches and defaults")
    void givenBuilder_whenBuilt_thenPreservesTypedBranchesAndDefaults() {
        PullRequestRef defaults = PullRequestRef.builder().number(42L).draft(true).build();
        assertThat(defaults.number()).isEqualTo(42L);
        assertThat(defaults.headBranch()).isEqualTo(BranchName.of("main"));
        assertThat(defaults.baseBranch()).isEqualTo(BranchName.of("main"));
        assertThat(defaults.draft()).isTrue();

        PullRequestRef updated = defaults.toBuilder()
            .headBranch(BranchName.of("feature/TASK-42"))
            .draft(false)
            .build();
        assertThat(updated.headBranch()).isEqualTo(BranchName.of("feature/TASK-42"));
        assertThat(updated.draft()).isFalse();
    }
}
