package guru.thomasweber.devagent.cognitive;

/**
 * Character-by-character lookahead cursor used by {@link ErrorSignatureExtractor} normalization rules.
 */
final class ScanCursor {

    private final String input;
    private final StringBuilder output;
    private int offset;

    ScanCursor(String input, StringBuilder output) {
        this(input, output, 0);
    }

    private ScanCursor(String input, StringBuilder output, int offset) {
        this.input = input;
        this.output = output;
        this.offset = offset;
    }

    ScanCursor fork() {
        return new ScanCursor(input, output, offset);
    }

    void setOffset(int offset) {
        this.offset = offset;
    }

    void advance() {
        this.offset++;
    }

    boolean isEof() {
        return offset >= input.length();
    }

    char current() {
        return input.charAt(offset);
    }

    SignatureNormalizationRule.Match match(String replacement) {
        return new SignatureNormalizationRule.Match(offset, replacement);
    }

    boolean isDigit() {
        return offset < input.length() && Character.isDigit(input.charAt(offset));
    }

    boolean isAtTokenBoundary() {
        return offset >= input.length() || !Character.isLetterOrDigit(input.charAt(offset));
    }

    boolean hasPrecedingWordChar() {
        return offset > 0 && Character.isLetterOrDigit(input.charAt(offset - 1));
    }

    boolean hasPrecedingWordCharOrDot() {
        if (offset <= 0) {
            return false;
        }
        char prev = input.charAt(offset - 1);
        return Character.isLetterOrDigit(prev) || prev == '.';
    }

    boolean hasPrecedingLinuxPathBoundary() {
        if (offset <= 0) {
            return true;
        }
        char prev = input.charAt(offset - 1);
        return Character.isWhitespace(prev) || prev == '[' || prev == '(' || prev == '\'' || prev == '"' || prev == ':';
    }

    void skip(int count) {
        this.offset += count;
    }

    int skipDigits() {
        int start = offset;
        while (offset < input.length() && Character.isDigit(input.charAt(offset))) {
            offset++;
        }
        return offset - start;
    }

    int skipHexDigits() {
        int start = offset;
        while (offset < input.length() && isHexDigit(input.charAt(offset))) {
            offset++;
        }
        return offset - start;
    }

    void skipDecimalNumber() {
        skipDigits();
        if (offset + 1 < input.length() && input.charAt(offset) == '.' && Character.isDigit(input.charAt(offset + 1))) {
            offset += 2;
            skipDigits();
        }
    }

    int skipWhitespace() {
        int start = offset;
        while (offset < input.length() && Character.isWhitespace(input.charAt(offset))) {
            offset++;
        }
        return offset - start;
    }

    void skipInlineWhitespace() {
        while (offset < input.length() && (input.charAt(offset) == ' ' || input.charAt(offset) == '\t')) {
            offset++;
        }
    }

    void skipWhileDigitsOrColon() {
        while (offset < input.length() && (Character.isDigit(input.charAt(offset)) || input.charAt(offset) == ':')) {
            offset++;
        }
    }

    boolean consumeIf(char expected) {
        if (offset < input.length() && input.charAt(offset) == expected) {
            offset++;
            return true;
        }
        return false;
    }

    boolean consumeIf(String expected) {
        if (input.startsWith(expected, offset)) {
            offset += expected.length();
            return true;
        }
        return false;
    }

    boolean consumeIfIgnoreCase(String expected) {
        if (input.regionMatches(true, offset, expected, 0, expected.length())) {
            offset += expected.length();
            return true;
        }
        return false;
    }

    boolean consumeAnyIgnoreCase(String... candidates) {
        for (String candidate : candidates) {
            if (consumeIfIgnoreCase(candidate)) {
                return true;
            }
        }
        return false;
    }

    boolean consumePattern(String pattern) {
        if (offset + pattern.length() > input.length()) {
            return false;
        }
        for (int k = 0; k < pattern.length(); k++) {
            if (!matchesPatternChar(pattern.charAt(k), input.charAt(offset + k))) {
                return false;
            }
        }
        offset += pattern.length();
        return true;
    }

    private static boolean matchesPatternChar(char patternChar, char actual) {
        if (patternChar == '#') {
            return Character.isDigit(actual);
        }
        if (patternChar == ' ') {
            return actual == ' ' || actual == 'T';
        }
        return actual == patternChar;
    }

    char consumeWindowsDrive() {
        if (offset + 3 <= input.length()
            && Character.isLetter(input.charAt(offset))
            && input.charAt(offset + 1) == ':'
            && (input.charAt(offset + 2) == '\\' || input.charAt(offset + 2) == '/')) {
            char sep = input.charAt(offset + 2);
            offset += 3;
            return sep;
        }
        return 0;
    }

    boolean consumePathWithExtension(char separator) {
        int lastSlash = -1;
        int slashCount = 0;
        if (offset > 0 && input.charAt(offset - 1) == separator) {
            lastSlash = offset - 1;
            slashCount = 1;
        }
        int lastDot = -1;
        while (offset < input.length() && !isPathTerminator()) {
            char c = input.charAt(offset);
            if (c == separator) {
                lastSlash = offset;
                slashCount++;
            } else if (c == '.') {
                lastDot = offset;
            } else if (!isPathChar(c)) {
                break;
            }
            offset++;
        }
        return slashCount >= 1 && lastDot > lastSlash && lastDot + 1 < offset;
    }

    boolean outputEndsWith(String suffix) {
        if (output.length() < suffix.length()) {
            return false;
        }
        int start = output.length() - suffix.length();
        for (int k = 0; k < suffix.length(); k++) {
            if (output.charAt(start + k) != suffix.charAt(k)) {
                return false;
            }
        }
        return true;
    }

    boolean hasPrecedingSourceExtension() {
        int k = offset - 1;
        int extLen = 0;
        while (k >= 0 && extLen <= 8) {
            char c = input.charAt(k);
            if (c == '.') {
                return extLen >= 1 && k > 0 && Character.isLetterOrDigit(input.charAt(k - 1));
            }
            if (!Character.isLetterOrDigit(c) && c != '_') {
                return false;
            }
            extLen++;
            k--;
        }
        return false;
    }

    boolean isEmailDomain() {
        if (offset >= input.length() || input.charAt(offset) != '.') {
            return false;
        }
        int k = offset + 1;
        while (k < input.length() && Character.isLetter(input.charAt(k))) {
            k++;
        }
        int tldLen = k - (offset + 1);
        return tldLen >= 2 && tldLen <= 10 && (k >= input.length() || !Character.isLetterOrDigit(input.charAt(k)));
    }

    private boolean isPathTerminator() {
        if (offset >= input.length()) {
            return true;
        }
        char c = input.charAt(offset);
        if (Character.isWhitespace(c) || c == '[') {
            return true;
        }
        if (c == ':' && offset + 1 < input.length()) {
            char next = input.charAt(offset + 1);
            return next == '[' || Character.isDigit(next);
        }
        return false;
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isPathChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == '.';
    }
}
