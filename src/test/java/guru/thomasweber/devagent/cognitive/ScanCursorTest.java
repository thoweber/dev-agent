package guru.thomasweber.devagent.cognitive;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ScanCursorTest {

    @Test
    @DisplayName("Given forked probe - when probe advances and fails - then original cursor offset remains isolated")
    void givenForkedProbe_whenProbeAdvances_thenOriginalOffsetIsolated() {
        StringBuilder output = new StringBuilder();
        ScanCursor cursor = new ScanCursor("12.34ms next", output);

        ScanCursor probe = cursor.fork();
        probe.skipDecimalNumber();
        assertThat(probe.current()).isEqualTo('m');
        assertThat(cursor.current()).isEqualTo('1');

        probe.skip(2);
        assertThat(probe.isAtTokenBoundary()).isTrue();
        SignatureNormalizationRule.Match match = probe.match("<DURATION>");
        assertThat(match.endIndex()).isEqualTo(7);
        assertThat(match.replacement()).isEqualTo("<DURATION>");
    }

    @Test
    @DisplayName("Given input with hex, whitespace, and EOF - when cursor advances - then reports boundaries accurately")
    void givenInput_whenCursorAdvances_thenReportsBoundaries() {
        ScanCursor cursor = new ScanCursor("ab12   ", new StringBuilder());

        assertThat(cursor.isEof()).isFalse();
        assertThat(cursor.skipHexDigits()).isEqualTo(4);
        assertThat(cursor.skipWhitespace()).isEqualTo(3);
        assertThat(cursor.isEof()).isTrue();
        assertThat(cursor.isDigit()).isFalse();
    }
}
