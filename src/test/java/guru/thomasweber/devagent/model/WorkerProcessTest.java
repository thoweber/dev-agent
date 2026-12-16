package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerProcessTest {

    @Test
    @DisplayName("Given invalid or non-positive PIDs - when constructed or resolved via from - then rejects or returns empty")
    void givenInvalidPids_whenConstructed_thenRejectsOrReturnsEmpty() {
        assertThatThrownBy(() -> WorkerProcess.of(0L))
            .isInstanceOf(IllegalArgumentException.class);
        Instant now = Instant.now();
        assertThatThrownBy(() -> WorkerProcess.of(-5L, now))
            .isInstanceOf(IllegalArgumentException.class);

        assertThat(WorkerProcess.fromPid(0L)).isEmpty();
        assertThat(WorkerProcess.fromPid(-1L)).isEmpty();
        assertThatThrownBy(() -> WorkerProcess.fromState(null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> WorkerProcess.of(1L, null))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("Given current or live process - when matched against ProcessHandle - then detects liveness and recycled PID drift")
    void givenLiveProcess_whenMatched_thenDetectsLivenessAndRecycledPidDrift() {
        WorkerProcess current = WorkerProcess.current();
        assertThat(current.pid()).isEqualTo(ProcessHandle.current().pid());
        assertThat(current.startedAt()).isPresent();
        assertThat(current.isAlive()).isTrue();
        assertThat(current.matches(ProcessHandle.current())).isTrue();
        assertThatThrownBy(() -> current.matches(null))
            .isInstanceOf(NullPointerException.class);

        WorkerProcess wrongPid = WorkerProcess.of(current.pid() + 999_999L, current.startedAt().orElseThrow());
        assertThat(wrongPid.matches(ProcessHandle.current())).isFalse();

        WorkerProcess driftedStart = WorkerProcess.of(current.pid(), Instant.now().minusSeconds(3600));
        assertThat(driftedStart.isAlive()).isFalse();

        WorkerProcess unknownStart = WorkerProcess.withUnknownStartTime(current.pid());
        assertThat(unknownStart.startedAt()).isEmpty();
        assertThat(unknownStart.isAlive()).isTrue();

        WorktreeState state = WorktreeStateMother.active("TASK-WP-1", current.pid()).toBuilder()
            .pidStartedAt(current.startedAt().orElseThrow())
            .build();
        Optional<WorkerProcess> fromState = WorkerProcess.fromState(state);
        assertThat(fromState).isPresent().contains(current);
        assertThat(WorkerProcess.fromState(state.toBuilder().pid(Pid.NONE).build())).isEmpty();
        assertThat(WorkerProcess.fromState(state.toBuilder().pidStartedAt(Instant.EPOCH).build()))
            .contains(unknownStart);
        assertThat(current)
            .isEqualTo(WorkerProcess.of(current.pid(), current.startedAt().orElseThrow()))
            .hasSameHashCodeAs(WorkerProcess.of(current.pid(), current.startedAt().orElseThrow()))
            .isNotEqualTo(wrongPid)
            .isNotEqualTo(unknownStart)
            .isNotEqualTo("not-a-process");
        assertThat(current.toString()).contains(String.valueOf(current.pid()));
        assertThatThrownBy(() -> current.terminateGracefully(null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> WorkerProcess.withUnknownStartTime(0L))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Given live subprocess - when terminateGracefully called - then destroys child cleanly and skips current JVM")
    void givenSubprocess_whenTerminated_thenStopsChildAndProtectsCurrentJvm() throws Exception {
        WorkerProcess.current().terminateGracefully(Duration.ofMillis(50));
        assertThat(WorkerProcess.current().isAlive()).isTrue();

        Process sleeper = new ProcessBuilder("sleep", "30").start();
        try {
            WorkerProcess child = WorkerProcess.of(sleeper.pid());
            assertThat(child.isAlive()).isTrue();

            child.terminateGracefully();
            sleeper.waitFor();
            assertThat(child.isAlive()).isFalse();
        } finally {
            sleeper.destroyForcibly();
        }

        // Stubborn child ignoring SIGTERM forces destroyForcibly after grace timeout; non-existent PID has empty startedAt
        WorkerProcess nonexistent = WorkerProcess.of(999_999_999L);
        assertThat(nonexistent.startedAt()).isEmpty();
        assertThat(nonexistent.isAlive()).isFalse();

        Process stubborn = new ProcessBuilder("sh", "-c", "trap '' TERM; sleep 30").start();
        try {
            WorkerProcess proc = WorkerProcess.of(stubborn.pid());
            proc.terminateGracefully(Duration.ofMillis(25));
            stubborn.waitFor();
            assertThat(proc.isAlive()).isFalse();
        } finally {
            stubborn.destroyForcibly();
        }
    }
}
