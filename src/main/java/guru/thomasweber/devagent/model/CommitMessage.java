package guru.thomasweber.devagent.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Non-blank validated Git commit message value object.
 */
@RegisterForReflection
public record CommitMessage(@JsonValue String value) {

    public CommitMessage {
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Commit message must not be blank");
        }
        value = trimmed;
    }

    @JsonCreator
    public static CommitMessage of(String raw) {
        return new CommitMessage(raw);
    }

    @Override
    public String toString() {
        return value;
    }
}
