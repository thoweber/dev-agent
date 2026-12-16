package guru.thomasweber.devagent.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Strongly-typed OS process identifier value object.
 */
@RegisterForReflection
public record Pid(@JsonValue long value) {

    public static final Pid NONE = new Pid(0L);

    public Pid {
        if (value < 0L) {
            throw new IllegalArgumentException("pid must be non-negative");
        }
    }

    @JsonCreator
    public static Pid of(long value) {
        return new Pid(value);
    }

    public boolean isPresent() {
        return value > 0L;
    }

    @Override
    public String toString() {
        return Long.toString(value);
    }
}
