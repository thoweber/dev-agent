package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable handle describing active per-session logging configuration and sinks.
 */
@RegisterForReflection
public final class SessionLoggingHandle {

    private final SessionId sessionId;
    private final LogVerbosity verbosity;
    private final @Nullable Path sessionLogFile;
    private final boolean consoleEnabled;

    private SessionLoggingHandle(
        SessionId sessionId,
        LogVerbosity verbosity,
        @Nullable Path sessionLogFile,
        boolean consoleEnabled
    ) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId must not be null");
        this.verbosity = Objects.requireNonNull(verbosity, "verbosity must not be null");
        this.sessionLogFile = sessionLogFile;
        this.consoleEnabled = consoleEnabled;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        Builder builder = new Builder()
            .sessionId(sessionId)
            .verbosity(verbosity)
            .consoleEnabled(consoleEnabled);
        if (Objects.nonNull(sessionLogFile)) {
            builder.sessionLogFile(sessionLogFile);
        }
        return builder;
    }

    public SessionId sessionId() {
        return sessionId;
    }

    public LogVerbosity verbosity() {
        return verbosity;
    }

    public Optional<Path> sessionLogFile() {
        return Optional.ofNullable(sessionLogFile);
    }

    public boolean consoleEnabled() {
        return consoleEnabled;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof SessionLoggingHandle other)) {
            return false;
        }
        return consoleEnabled == other.consoleEnabled
            && Objects.equals(sessionId, other.sessionId)
            && verbosity == other.verbosity
            && Objects.equals(sessionLogFile, other.sessionLogFile);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sessionId, verbosity, sessionLogFile, consoleEnabled);
    }

    @Override
    public String toString() {
        return "SessionLoggingHandle[sessionId=" + sessionId
            + ", verbosity=" + verbosity
            + ", sessionLogFile=" + Optional.ofNullable(sessionLogFile)
            + ", consoleEnabled=" + consoleEnabled + "]";
    }

    /**
     * Fluent builder for {@link SessionLoggingHandle} preserving encapsulated nullable storage.
     */
    public static final class Builder {

        private SessionId sessionId = SessionId.of("session");
        private LogVerbosity verbosity = LogVerbosity.OFF;
        private @Nullable Path sessionLogFile;
        private boolean consoleEnabled;

        private Builder() {
        }

        public Builder sessionId(SessionId sessionId) {
            this.sessionId = Objects.requireNonNull(sessionId, "sessionId must not be null");
            return this;
        }

        public Builder verbosity(LogVerbosity verbosity) {
            this.verbosity = Objects.requireNonNull(verbosity, "verbosity must not be null");
            return this;
        }

        public Builder sessionLogFile(Path sessionLogFile) {
            this.sessionLogFile = Objects.requireNonNull(sessionLogFile, "sessionLogFile must not be null");
            return this;
        }

        public Builder withoutSessionLogFile() {
            this.sessionLogFile = null;
            return this;
        }

        public Builder consoleEnabled(boolean consoleEnabled) {
            this.consoleEnabled = consoleEnabled;
            return this;
        }

        public SessionLoggingHandle build() {
            return new SessionLoggingHandle(sessionId, verbosity, sessionLogFile, consoleEnabled);
        }
    }
}
