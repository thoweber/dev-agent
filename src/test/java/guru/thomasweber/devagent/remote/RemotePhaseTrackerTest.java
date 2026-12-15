package guru.thomasweber.devagent.remote;

import guru.thomasweber.devagent.entity.TaskPersistenceService;
import guru.thomasweber.devagent.model.TaskStatus;
import guru.thomasweber.devagent.model.WorktreeState;
import guru.thomasweber.devagent.testutil.JacksonTestFixture;
import guru.thomasweber.devagent.testutil.WorktreeStateMother;
import guru.thomasweber.devagent.workspace.SecretRedactionFilter;
import guru.thomasweber.devagent.workspace.StateSocketService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RemotePhaseTrackerTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("Given state and persistence services - when emitting remote phase - then writes heartbeat and redacted audit")
    void givenStateAndPersistence_whenEmittingPhase_thenUpdatesHeartbeatAndPersistence() {
        StateSocketService socketService = mock(StateSocketService.class);
        TaskPersistenceService persistenceService = mock(TaskPersistenceService.class);
        RemotePhaseTracker tracker = new RemotePhaseTracker(socketService, persistenceService, new SecretRedactionFilter());
        WorktreeState state = WorktreeStateMother.builder("TASK-9")
            .branch("feature/TASK-9-demo")
            .worktreePath(tempDir.toString())
            .build();

        tracker.emitPhase(tempDir, state, "CI_POLLING", "Polling token=ghp_1234567890abcdefghijklmnopqrstuvwxyz1234");

        verify(socketService).writeHeartbeat(eq(tempDir), argThat(updated ->
            updated.status() == TaskStatus.CI_POLLING
                && "CI_POLLING".equals(updated.phase())
                && !updated.lastMessage().contains("ghp_1234567890")
        ));
        verify(persistenceService).recordStateChange(
            argThat(evt -> "CI_POLLING".equals(evt.phaseName()) && !evt.stepSummary().contains("ghp_1234567890")),
            argThat(out -> !out.value().contains("ghp_1234567890"))
        );

        doThrow(new IllegalStateException("db closed")).when(persistenceService).recordStateChange(any(), any());
        tracker.emitPhase(tempDir, state, "PR_PROMOTED", "Promoted");

        RemotePhaseTracker noPersistenceTracker = new RemotePhaseTracker(
            JacksonTestFixture.stateSocketService(),
            null,
            new SecretRedactionFilter()
        );
        noPersistenceTracker.emitPhase(tempDir, state, "CI_POLLING", "No persistence heartbeat");
    }
}
