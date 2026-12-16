package guru.thomasweber.devagent.cognitive;

import guru.thomasweber.devagent.workspace.DigestUtils;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.List;
import java.util.Optional;

/**
 * Normalizes compiler and linter error traces by masking volatile environment variables,
 * absolute filesystem paths, line/column coordinates, and timestamps (ADR-009).
 * Operates via a high-performance single-pass character scanner with ordered rules.
 */
@ApplicationScoped
public class ErrorSignatureExtractor {

    public static final int MAX_INPUT_CHARS = 65536;

    private final List<SignatureNormalizationRule> rules = SignatureRules.ordered();

    public String extractNormalizedText(String rawTrace) {
        if (rawTrace.isBlank()) {
            return "";
        }
        String input = truncateHeadTail(rawTrace);
        StringBuilder sb = new StringBuilder(input.length());
        ScanCursor cursor = new ScanCursor(input, sb);
        boolean pendingSpace = false;

        while (!cursor.isEof()) {
            char c = cursor.current();
            if (Character.isWhitespace(c)) {
                pendingSpace = !sb.isEmpty();
                cursor.advance();
                continue;
            }
            Optional<SignatureNormalizationRule.Match> matchOpt = matchFirstRule(cursor);
            if (pendingSpace) {
                sb.append(' ');
                pendingSpace = false;
            }
            if (matchOpt.isPresent()) {
                SignatureNormalizationRule.Match match = matchOpt.get();
                sb.append(match.replacement());
                cursor.setOffset(match.endIndex());
            } else {
                sb.append(c);
                cursor.advance();
            }
        }
        return sb.toString().trim();
    }

    public String extractSignature(String rawTrace) {
        return DigestUtils.sha256Hex(extractNormalizedText(rawTrace));
    }

    private static String truncateHeadTail(String rawTrace) {
        if (rawTrace.length() <= MAX_INPUT_CHARS) {
            return rawTrace;
        }
        int headLen = MAX_INPUT_CHARS / 4;
        String marker = "\n...\n";
        int tailStart = rawTrace.length() - (MAX_INPUT_CHARS - headLen - marker.length());
        return rawTrace.substring(0, headLen) + marker + rawTrace.substring(tailStart);
    }

    private Optional<SignatureNormalizationRule.Match> matchFirstRule(ScanCursor cursor) {
        for (SignatureNormalizationRule rule : rules) {
            Optional<SignatureNormalizationRule.Match> match = rule.tryMatch(cursor);
            if (match.isPresent()) {
                return match;
            }
        }
        return Optional.empty();
    }
}
