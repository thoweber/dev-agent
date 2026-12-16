package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Strongly-typed immutable identity and lifecycle handle for an OS worker process.
 * Guards against OS PID recycling via start-timestamp comparison and encapsulates
 * graceful-then-forcible process termination.
 */
@RegisterForReflection
public final class WorkerProcess {

    private static final long PID_START_TOLERANCE_SECONDS = 2L;
    private static final Duration DEFAULT_GRACE_PERIOD = Duration.ofMillis(100);

    private final long pid;
    private final @Nullable Instant startedAt;

    private WorkerProcess(long pid, @Nullable Instant startedAt) {
        if (pid <= 0) {
            throw new IllegalArgumentException("PID must be positive: " + pid);
        }
        this.pid = pid;
        this.startedAt = startedAt;
    }

    public static WorkerProcess current() {
        return of(ProcessHandle.current().pid());
    }

    public static WorkerProcess of(long pid) {
        return new WorkerProcess(pid, resolveStartInstant(pid).orElse(null));
    }

    public static WorkerProcess of(long pid, Instant startedAt) {
        return new WorkerProcess(pid, Objects.requireNonNull(startedAt, "startedAt must not be null"));
    }

    public static WorkerProcess withUnknownStartTime(long pid) {
        return new WorkerProcess(pid, null);
    }

    public static Optional<WorkerProcess> fromPid(long pid) {
        if (pid <= 0) {
            return Optional.empty();
        }
        return Optional.of(new WorkerProcess(pid, null));
    }

    public static Optional<WorkerProcess> fromState(WorktreeState state) {
        Objects.requireNonNull(state, "state must not be null");
        long statePid = state.pid().value();
        if (!state.pid().isPresent()) {
            return Optional.empty();
        }
        Instant stateStartedAt = state.pidStartedAt();
        if (!Instant.EPOCH.equals(stateStartedAt)) {
            return Optional.of(new WorkerProcess(statePid, stateStartedAt));
        }
        return Optional.of(new WorkerProcess(statePid, null));
    }

    public long pid() {
        return pid;
    }

    public Optional<Instant> startedAt() {
        return Optional.ofNullable(startedAt);
    }

    public boolean isAlive() {
        return resolveAliveHandle().isPresent();
    }

    public boolean matches(ProcessHandle handle) {
        Objects.requireNonNull(handle, "handle must not be null");
        if (!handle.isAlive() || handle.pid() != pid) {
            return false;
        }
        if (Objects.isNull(startedAt)) {
            return true;
        }
        Optional<Instant> actualStart = handle.info().startInstant();
        if (actualStart.isEmpty()) {
            return true;
        }
        return Duration.between(startedAt, actualStart.get()).abs().toSeconds() <= PID_START_TOLERANCE_SECONDS;
    }

    public void terminateGracefully() {
        terminateGracefully(DEFAULT_GRACE_PERIOD);
    }

    public void terminateGracefully(Duration gracePeriod) {
        Objects.requireNonNull(gracePeriod, "gracePeriod must not be null");
        if (pid == ProcessHandle.current().pid()) {
            return;
        }
        long waitMs = Math.max(1L, gracePeriod.toMillis());
        resolveAliveHandle().ifPresent(handle -> {
            handle.destroy();
            try {
                handle.onExit().get(waitMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException _) {
                // Process still alive after grace period; fall through to destroyForcibly
            }
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
        });
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof WorkerProcess other)) {
            return false;
        }
        return pid == other.pid && Objects.equals(startedAt, other.startedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(pid, startedAt);
    }

    @Override
    public String toString() {
        return "WorkerProcess[pid=" + pid + ", startedAt=" + Optional.ofNullable(startedAt) + "]";
    }

    private Optional<ProcessHandle> resolveAliveHandle() {
        return ProcessHandle.of(pid).filter(this::matches);
    }

    private static Optional<Instant> resolveStartInstant(long pid) {
        return ProcessHandle.of(pid)
            .flatMap(handle -> handle.info().startInstant());
    }
}
