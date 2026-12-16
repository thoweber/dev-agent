package guru.thomasweber.devagent.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Strongly-typed value object wrapping human-readable status or agent chat messages.
 */
@RegisterForReflection
public record ChatMessage(@JsonValue String value) {

    public static final ChatMessage EMPTY = new ChatMessage("");

    @JsonCreator
    public static ChatMessage of(String value) {
        return new ChatMessage(value);
    }

    public boolean isBlank() {
        return value.isBlank();
    }

    @Override
    public String toString() {
        return value;
    }
}
