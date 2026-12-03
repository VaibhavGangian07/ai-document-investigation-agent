package com.northwind.investigator.retrieval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Language-level (not domain-level) text analysis for keyword search: lower-casing,
 * splitting on non-alphanumerics, dropping common English stop words and light
 * plural stripping. Numbers and identifiers are kept, since exact values such as
 * "15" or "L5" are often what keyword search is best at.
 */
public final class KeywordAnalyzer {

    private static final Pattern TOKEN = Pattern.compile("[\\p{L}\\p{N}]+");

    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "been", "but", "by", "can", "do", "does", "for",
            "from", "had", "has", "have", "how", "i", "if", "in", "into", "is", "it", "its", "may", "me",
            "my", "of", "on", "or", "our", "so", "than", "that", "the", "their", "them", "then", "there",
            "these", "they", "this", "to", "was", "we", "were", "what", "when", "where", "which", "who",
            "will", "with", "would", "you", "your");

    private KeywordAnalyzer() {
    }

    public static List<String> terms(String text) {
        List<String> terms = new ArrayList<>();
        Matcher m = TOKEN.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String token = m.group();
            if (!STOP_WORDS.contains(token)) {
                terms.add(stem(token));
            }
        }
        return terms;
    }

    public static Map<String, Integer> frequencies(List<String> terms) {
        Map<String, Integer> tf = new HashMap<>();
        for (String term : terms) {
            tf.merge(term, 1, Integer::sum);
        }
        return Map.copyOf(tf);
    }

    /** Minimal plural normalization: "policies" -> "policy", "weeks" -> "week". */
    static String stem(String token) {
        if (token.length() > 4 && token.endsWith("ies")) {
            return token.substring(0, token.length() - 3) + "y";
        }
        if (token.length() > 3 && token.endsWith("s") && !token.endsWith("ss") && !token.endsWith("us")
                && Character.isLetter(token.charAt(token.length() - 2))) {
            return token.substring(0, token.length() - 1);
        }
        return token;
    }
}
