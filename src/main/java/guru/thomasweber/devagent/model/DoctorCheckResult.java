package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

/**
 * Immutable result of a single {@code dev-agent doctor} diagnostic check.
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record DoctorCheckResult(
    String name,
    CheckStatus status,
    String detail,
    String fixApplied
) {

    @RegisterForReflection
    public enum CheckStatus {
        OK,
        WARN,
        FAIL
    }

    public static DoctorCheckResult ok(String name, String detail) {
        return DoctorCheckResult.builder().name(name).status(CheckStatus.OK).detail(detail).fixApplied("").build();
    }

    public static DoctorCheckResult warn(String name, String detail) {
        return DoctorCheckResult.builder().name(name).status(CheckStatus.WARN).detail(detail).fixApplied("").build();
    }

    public static DoctorCheckResult fail(String name, String detail) {
        return DoctorCheckResult.builder().name(name).status(CheckStatus.FAIL).detail(detail).fixApplied("").build();
    }
}
