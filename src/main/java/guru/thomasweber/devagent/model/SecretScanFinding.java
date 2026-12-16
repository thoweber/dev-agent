package guru.thomasweber.devagent.model;

import io.quarkus.runtime.annotations.RegisterForReflection;
import lombok.Builder;

/**
 * Redacted pre-commit secret or high-entropy finding (never containing the raw secret value) (ADR-018).
 */
@RegisterForReflection
@Builder(toBuilder = true)
public record SecretScanFinding(
    String filePath,
    int lineNumber,
    String ruleName,
    String redactionNotice
) {
}
