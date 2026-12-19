package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.nio.file.Path;
import java.util.UUID;

/**
 * Immutable input parameters used to initialize opt-in per-session logging.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record SessionLoggingRequest(
    Path workspaceRoot,
    int cliVerbosityCount,
    LoggingSettings loggingSettings,
    SessionId sessionId,
    String commandName
) {
    public static SessionLoggingRequestBuilder builder() {
        return new SessionLoggingRequestBuilder()
            .workspaceRoot(Path.of("."))
            .loggingSettings(LoggingSettings.builder().build())
            .sessionId(SessionId.of("sess-" + UUID.randomUUID().toString().substring(0, 12)))
            .commandName("dev-agent");
    }
}
