package guru.thomasweber.devagent.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Self-validating Git commit SHA or ref value object preventing flag injection and range traversal.
 */
@RegisterForReflection
public record CommitSha(@JsonValue String value) {

    public CommitSha {
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("-") || trimmed.contains("..")) {
            throw new SecurityException("Invalid or unsafe Git commit ref: " + value);
        }
        value = trimmed;
    }

    @JsonCreator
    public static CommitSha of(String raw) {
        return new CommitSha(raw);
    }

    @Override
    public String toString() {
        return value;
    }
}
