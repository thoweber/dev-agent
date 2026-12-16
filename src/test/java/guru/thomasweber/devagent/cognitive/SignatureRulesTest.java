package guru.thomasweber.devagent.cognitive;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SignatureRulesTest {

    @Test
    @DisplayName("Given ordered rules - when applied to volatile tokens - then matches in expected precedence")
    void givenOrderedRules_whenMatched_thenNormalizesInPrecedenceOrder() {
        List<SignatureNormalizationRule> rules = SignatureRules.ordered();
        assertThat(rules).hasSize(6);

        String addrInput = "@1a2b3c4d";
        ScanCursor addrCursor = new ScanCursor(addrInput, new StringBuilder());
        assertThat(rules.get(0).tryMatch(addrCursor))
            .isPresent()
            .get()
            .extracting(SignatureNormalizationRule.Match::replacement)
            .isEqualTo(SignatureRules.ADDR_REPLACEMENT);

        String tsInput = "2026-12-17 00:15:00.123Z";
        ScanCursor tsCursor = new ScanCursor(tsInput, new StringBuilder());
        assertThat(rules.get(1).tryMatch(tsCursor))
            .isPresent()
            .get()
            .extracting(SignatureNormalizationRule.Match::replacement)
            .isEqualTo(SignatureRules.TIME_REPLACEMENT);

        String durInput = "42.5 ms";
        ScanCursor durCursor = new ScanCursor(durInput, new StringBuilder());
        assertThat(rules.get(3).tryMatch(durCursor))
            .isPresent()
            .get()
            .extracting(SignatureNormalizationRule.Match::replacement)
            .isEqualTo(SignatureRules.DURATION_REPLACEMENT);
    }
}
