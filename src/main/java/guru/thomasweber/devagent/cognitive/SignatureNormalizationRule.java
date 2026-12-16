package guru.thomasweber.devagent.cognitive;

import java.util.Optional;

/**
 * Single-pass token normalization rule operating on a {@link ScanCursor}.
 */
@FunctionalInterface
interface SignatureNormalizationRule {

    Optional<Match> tryMatch(ScanCursor cursor);

    record Match(int endIndex, String replacement) {}
}
