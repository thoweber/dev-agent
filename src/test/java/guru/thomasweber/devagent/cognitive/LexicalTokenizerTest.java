package guru.thomasweber.devagent.cognitive;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LexicalTokenizerTest {

    @Test
    @DisplayName("Given blank text - when tokenize called - then returns empty list")
    void givenBlankText_whenTokenize_thenReturnsEmptyList() {
        assertThat(LexicalTokenizer.tokenize("   \t\n  ")).isEmpty();
    }

    @Test
    @DisplayName("Given camelCase, snake_case, kebab-case, and stopwords - when tokenize called - then splits, filters, and stems")
    void givenMixedIdentifiersAndStopwords_whenTokenize_thenSplitsFiltersAndStems() {
        List<String> tokens = LexicalTokenizer.tokenize(
            "The HTTPServerConfiguration and user_service-controller are validating requests"
        );

        assertThat(tokens)
            .contains("http", "serv", "configurat", "user", "servic", "controll", "validat", "request")
            .doesNotContain("the", "and", "are");
    }
}
