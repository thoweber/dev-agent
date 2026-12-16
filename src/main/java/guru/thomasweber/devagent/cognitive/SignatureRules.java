package guru.thomasweber.devagent.cognitive;

import java.util.List;
import java.util.Optional;

/**
 * Ordered set of volatile-token normalization rules for {@link ErrorSignatureExtractor}.
 */
final class SignatureRules {

    static final String ADDR_REPLACEMENT = "@<ADDR>";
    static final String TIME_REPLACEMENT = "<TIME>";
    static final String DURATION_REPLACEMENT = "<DURATION>";
    static final String LINE_COL_REPLACEMENT = ":<LINE>:<COL>";
    static final String PATH_REPLACEMENT = "<PATH>";

    private SignatureRules() {}

    static List<SignatureNormalizationRule> ordered() {
        return List.of(
            SignatureRules::tryMatchMemoryAddress,
            SignatureRules::tryMatchTimestamp,
            SignatureRules::tryMatchClockTime,
            SignatureRules::tryMatchDuration,
            SignatureRules::tryMatchLineColumn,
            SignatureRules::tryMatchPath
        );
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchMemoryAddress(ScanCursor cursor) {
        if (cursor.current() != '@') {
            return Optional.empty();
        }
        ScanCursor probe = cursor.fork();
        probe.skip(1);
        int hexCount = probe.skipHexDigits();
        if (hexCount < 6 || hexCount > 16 || !probe.isAtTokenBoundary() || probe.isEmailDomain()) {
            return Optional.empty();
        }
        return Optional.of(probe.match(ADDR_REPLACEMENT));
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchTimestamp(ScanCursor cursor) {
        ScanCursor probe = cursor.fork();
        if (!probe.consumePattern("####-##-## ##:##:##")) {
            return Optional.empty();
        }
        if (probe.consumeIf('.')) {
            probe.skipDigits();
        }
        if (!probe.consumeIf('Z')) {
            ScanCursor tzProbe = probe.fork();
            if ((tzProbe.consumeIf('+') || tzProbe.consumeIf('-')) && tzProbe.isDigit()) {
                tzProbe.skipWhileDigitsOrColon();
                probe = tzProbe;
            }
        }
        if (!probe.isAtTokenBoundary()) {
            return Optional.empty();
        }
        return Optional.of(probe.match(TIME_REPLACEMENT));
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchClockTime(ScanCursor cursor) {
        if (cursor.hasPrecedingWordChar()) {
            return Optional.empty();
        }
        ScanCursor probe = cursor.fork();
        if (!probe.consumePattern("##:##:##")) {
            return Optional.empty();
        }
        if (probe.consumeIf('.')) {
            probe.skipDigits();
        }
        if (!probe.isAtTokenBoundary()) {
            return Optional.empty();
        }
        return Optional.of(probe.match(TIME_REPLACEMENT));
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchDuration(ScanCursor cursor) {
        if (cursor.hasPrecedingWordCharOrDot() || !cursor.isDigit()) {
            return Optional.empty();
        }
        ScanCursor probe = cursor.fork();
        probe.skipDecimalNumber();
        probe.skipInlineWhitespace();
        if (!probe.consumeAnyIgnoreCase("milliseconds", "seconds", "ms", "s") || !probe.isAtTokenBoundary()) {
            return Optional.empty();
        }
        return Optional.of(probe.match(DURATION_REPLACEMENT));
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchLineColumn(ScanCursor cursor) {
        Optional<SignatureNormalizationRule.Match> bracket = tryMatchBracketLineCol(cursor);
        if (bracket.isPresent()) {
            return bracket;
        }
        Optional<SignatureNormalizationRule.Match> word = tryMatchWordLineCol(cursor);
        if (word.isPresent()) {
            return word;
        }
        return tryMatchColonLineCol(cursor);
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchBracketLineCol(ScanCursor cursor) {
        if (!cursor.outputEndsWith(PATH_REPLACEMENT) && !cursor.hasPrecedingSourceExtension()) {
            return Optional.empty();
        }
        ScanCursor probe = cursor.fork();
        if (!probe.consumeIf(":[") && !probe.consumeIf('[')) {
            return Optional.empty();
        }
        if (probe.skipDigits() == 0 || !probe.consumeIf(',')) {
            return Optional.empty();
        }
        probe.skipWhitespace();
        if (probe.skipDigits() == 0 || !probe.consumeIf(']')) {
            return Optional.empty();
        }
        return Optional.of(probe.match(LINE_COL_REPLACEMENT));
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchWordLineCol(ScanCursor cursor) {
        if (cursor.hasPrecedingWordChar()) {
            return Optional.empty();
        }
        ScanCursor probe = cursor.fork();
        if (!probe.consumeIfIgnoreCase("line") || probe.skipWhitespace() == 0 || probe.skipDigits() == 0) {
            return Optional.empty();
        }
        ScanCursor colProbe = probe.fork();
        colProbe.consumeIf(',');
        colProbe.skipWhitespace();
        if (colProbe.consumeAnyIgnoreCase("column", "col")) {
            colProbe.skipWhitespace();
            if (colProbe.skipDigits() > 0) {
                probe = colProbe;
            }
        }
        if (!probe.isAtTokenBoundary()) {
            return Optional.empty();
        }
        return Optional.of(probe.match(LINE_COL_REPLACEMENT));
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchColonLineCol(ScanCursor cursor) {
        if (cursor.current() != ':' || (!cursor.outputEndsWith(PATH_REPLACEMENT) && !cursor.hasPrecedingSourceExtension())) {
            return Optional.empty();
        }
        ScanCursor probe = cursor.fork();
        probe.skip(1);
        if (probe.skipDigits() == 0) {
            return Optional.empty();
        }
        ScanCursor colProbe = probe.fork();
        if (colProbe.consumeIf(':') && colProbe.skipDigits() > 0) {
            probe = colProbe;
        }
        if (!probe.isAtTokenBoundary()) {
            return Optional.empty();
        }
        return Optional.of(probe.match(LINE_COL_REPLACEMENT));
    }

    private static Optional<SignatureNormalizationRule.Match> tryMatchPath(ScanCursor cursor) {
        ScanCursor winProbe = cursor.fork();
        char sep = winProbe.consumeWindowsDrive();
        if (sep != 0 && winProbe.consumePathWithExtension(sep)) {
            return Optional.of(winProbe.match(PATH_REPLACEMENT));
        }
        if (cursor.current() == '/' && cursor.hasPrecedingLinuxPathBoundary()) {
            ScanCursor linuxProbe = cursor.fork();
            if (linuxProbe.consumePathWithExtension('/')) {
                return Optional.of(linuxProbe.match(PATH_REPLACEMENT));
            }
        }
        return Optional.empty();
    }
}
