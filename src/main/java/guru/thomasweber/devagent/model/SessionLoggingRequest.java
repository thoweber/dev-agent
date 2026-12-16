package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.config.DevAgentConfig.LoggingConfig;
import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable input parameters used to initialize opt-in per-session logging.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record SessionLoggingRequest(
    Path workspaceRoot,
    int cliVerbosityCount,
    LoggingConfig loggingConfig,
    SessionId sessionId,
    String commandName
) {
    public SessionLoggingRequest {
        workspaceRoot = Objects.requireNonNullElseGet(workspaceRoot, () -> Path.of("."));
        sessionId = Objects.requireNonNullElseGet(
            sessionId,
            () -> SessionId.of("sess-" + UUID.randomUUID().toString().substring(0, 12))
        );
        commandName = Objects.requireNonNullElse(commandName, "dev-agent");
    }
}
