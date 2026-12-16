package guru.thomasweber.devagent.model;

import guru.thomasweber.devagent.config.DevAgentConfig.LoggingConfig;
import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

import java.nio.file.Path;
import java.util.Optional;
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
    private static final LoggingConfig DEFAULT_LOGGING_CONFIG = new LoggingConfig() {
        @Override
        public boolean enabled() {
            return false;
        }

        @Override
        public String level() {
            return "WARN";
        }

        @Override
        public boolean fileEnabled() {
            return true;
        }

        @Override
        public boolean consoleEnabled() {
            return false;
        }

        @Override
        public Optional<String> dir() {
            return Optional.empty();
        }

        @Override
        public int maxFiles() {
            return 50;
        }
    };

    public static class SessionLoggingRequestBuilder {
        private Path workspaceRoot = Path.of(".");
        private LoggingConfig loggingConfig = DEFAULT_LOGGING_CONFIG;
        private SessionId sessionId = SessionId.of("sess-" + UUID.randomUUID().toString().substring(0, 12));
        private String commandName = "dev-agent";
    }
}
