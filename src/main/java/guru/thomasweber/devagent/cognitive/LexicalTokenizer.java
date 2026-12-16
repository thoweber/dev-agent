package guru.thomasweber.devagent.cognitive;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java lexical tokenizer and rule-based English stemmer for {@link Bm25Retriever}.
 */
final class LexicalTokenizer {

    private static final Pattern CAMEL_CASE_1 = Pattern.compile("([a-z])([A-Z])");
    private static final Pattern CAMEL_CASE_2 = Pattern.compile("([A-Z]+)([A-Z][a-z])");
    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-zA-Z0-9]+");

    private static final Set<String> STOPWORDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "a", "about", "above", "after", "again", "against", "all", "am", "an", "and", "any", "are", "as", "at",
        "be", "because", "been", "before", "being", "below", "between", "both", "but", "by", "could", "did",
        "do", "does", "doing", "down", "during", "each", "few", "for", "from", "further", "had", "has", "have",
        "having", "he", "her", "here", "hers", "herself", "him", "himself", "his", "how", "i", "if", "in",
        "into", "is", "it", "its", "itself", "just", "me", "more", "most", "my", "myself", "no", "nor", "not",
        "now", "of", "off", "on", "once", "only", "or", "other", "our", "ours", "ourselves", "out", "over",
        "own", "same", "she", "should", "so", "some", "such", "than", "that", "the", "their", "theirs", "them",
        "themselves", "then", "there", "these", "they", "this", "those", "through", "to", "too", "under",
        "until", "up", "very", "was", "we", "were", "what", "when", "where", "which", "while", "who", "whom",
        "why", "with", "would", "you", "your", "yours", "yourself", "yourselves"
    )));

    private static final List<StemmableSuffix> PLURAL_RULES = List.of(
        StemmableSuffix.replace("sses", "ss"),
        StemmableSuffix.replace("ies", "i"),
        StemmableSuffix.preserve("ss", "us", "is"),
        StemmableSuffix.strip(4, "s")
    );

    private static final List<StemmableSuffix> NOUN_RULES = List.of(
        StemmableSuffix.replace("ational", "at"),
        StemmableSuffix.replace("tional", "tion"),
        StemmableSuffix.replace("ization", "iz"),
        StemmableSuffix.replace("isation", "is"),
        StemmableSuffix.replace("ation", "at"),
        StemmableSuffix.replace("ator", "at"),
        StemmableSuffix.strip(6, "ment")
    );

    private static final List<StemmableSuffix> ADJECTIVE_RULES = List.of(
        StemmableSuffix.strip(5, "al"),
        StemmableSuffix.strip(6, "able", "ible"),
        StemmableSuffix.strip(5, "ive")
    );

    private static final List<StemmableSuffix> VERB_RULES = List.of(
        StemmableSuffix.strip(6, "ing"),
        StemmableSuffix.strip(5, "ed"),
        StemmableSuffix.strip(5, "er", "or"),
        StemmableSuffix.strip(5, "ize", "ise")
    );

    private static final List<StemmableSuffix> TRAILING_VOWEL_RULES = List.of(
        StemmableSuffix.strip(5, "e"),
        StemmableSuffix.replace(3, "i", "y")
    );

    private LexicalTokenizer() {}

    static List<String> tokenize(String text) {
        if (text.isBlank()) {
            return Collections.emptyList();
        }
        String s = CAMEL_CASE_1.matcher(text).replaceAll("$1 $2");
        s = CAMEL_CASE_2.matcher(s).replaceAll("$1 $2");
        s = s.replace('-', ' ').replace('_', ' ');

        String[] rawTokens = NON_ALPHANUMERIC.split(s);
        List<String> tokens = new ArrayList<>();
        for (String raw : rawTokens) {
            String lower = raw.trim().toLowerCase(Locale.ROOT);
            if (lower.length() < 2 || STOPWORDS.contains(lower)) {
                continue;
            }
            tokens.add(stem(lower));
        }
        return tokens;
    }

    private static String stem(String word) {
        if (word.length() <= 2) {
            return word;
        }
        String w = applyFirst(word, PLURAL_RULES);
        w = stemDerivational(w);
        return applyFirst(w, TRAILING_VOWEL_RULES);
    }

    private static String stemDerivational(String w) {
        String stemmed = applyFirst(w, NOUN_RULES);
        if (!stemmed.equals(w)) {
            return stemmed;
        }
        stemmed = applyFirst(w, ADJECTIVE_RULES);
        if (!stemmed.equals(w)) {
            return stemmed;
        }
        return applyFirst(w, VERB_RULES);
    }

    private static String applyFirst(String word, List<StemmableSuffix> rules) {
        for (StemmableSuffix rule : rules) {
            Optional<String> result = rule.stem(word);
            if (result.isPresent()) {
                return result.get();
            }
        }
        return word;
    }
}
