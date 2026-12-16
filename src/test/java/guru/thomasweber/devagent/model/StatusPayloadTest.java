package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StatusPayloadTest {

    @Test
    @DisplayName("Given mutable activeTasks list - when StatusPayload constructed - then copies defensively into immutable list")
    void givenMutableActiveTasks_whenConstructed_thenCopiesDefensively() {
        WorktreeState active = WorktreeStateMother.active("TASK-403", 999L);
        List<WorktreeState> mutable = new ArrayList<>(List.of(active));
        StatusPayload payload = new StatusPayload(mutable, "Found 1 active task.");
        mutable.clear();

        assertThat(payload.activeTasks()).containsExactly(active);
        assertThat(payload.message()).isEqualTo("Found 1 active task.");
        List<WorktreeState> activeTasks = payload.activeTasks();
        assertThatThrownBy(() -> activeTasks.add(active)).isInstanceOf(UnsupportedOperationException.class);
        assertThat(new StatusPayload(List.of(), "No active background tasks detected.").activeTasks()).isEmpty();
    }
}
