package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.util.Locale;

/**
 * Strongly-typed opt-in logging verbosity tiers separating {@code dev-agent} categories from third-party libraries.
 */
@RegisterForReflection
public enum LogVerbosity {

    OFF(LevelNames.OFF, LevelNames.OFF, 0),
    WARN(LevelNames.WARN, LevelNames.WARN, 1),
    INFO(LevelNames.INFO, LevelNames.INFO, 2),
    DEBUG(LevelNames.DEBUG, LevelNames.INFO, 3),
    ALL(LevelNames.ALL, LevelNames.DEBUG, 4);

    private static final class LevelNames {
        private static final String OFF = "OFF";
        private static final String WARN = "WARN";
        private static final String INFO = "INFO";
        private static final String DEBUG = "DEBUG";
        private static final String ALL = "ALL";

        private LevelNames() {}
    }

    private final String devAgentLevelName;
    private final String rootLevelName;
    private final int verbosityCount;

    LogVerbosity(String devAgentLevelName, String rootLevelName, int verbosityCount) {
        this.devAgentLevelName = devAgentLevelName;
        this.rootLevelName = rootLevelName;
        this.verbosityCount = verbosityCount;
    }

    public String devAgentLevelName() {
        return devAgentLevelName;
    }

    public String rootLevelName() {
        return rootLevelName;
    }

    public int verbosityCount() {
        return verbosityCount;
    }

    public boolean isEnabled() {
        return this != OFF;
    }

    public static LogVerbosity fromVerbosityCount(int count) {
        if (count <= 0) {
            return OFF;
        }
        return switch (count) {
            case 1 -> WARN;
            case 2 -> INFO;
            case 3 -> DEBUG;
            default -> ALL;
        };
    }

    public static LogVerbosity parse(String rawLevel) {
        if (rawLevel.isBlank()) {
            throw new IllegalArgumentException("Log verbosity level must not be null or blank");
        }
        String normalized = rawLevel.strip().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case LevelNames.OFF -> OFF;
            case "ERROR", LevelNames.WARN -> WARN;
            case LevelNames.INFO -> INFO;
            case LevelNames.DEBUG -> DEBUG;
            case "TRACE", LevelNames.ALL -> ALL;
            default -> throw new IllegalArgumentException("Unsupported log verbosity level: " + rawLevel);
        };
    }

    public static LogVerbosity resolveEffective(int cliVerbosityCount, LoggingSettings loggingSettings) {
        if (cliVerbosityCount > 0) {
            return fromVerbosityCount(cliVerbosityCount);
        }
        if (loggingSettings.enabled()) {
            return parse(loggingSettings.level());
        }
        return OFF;
    }
}
