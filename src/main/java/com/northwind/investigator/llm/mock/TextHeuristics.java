package com.northwind.investigator.llm.mock;

import com.northwind.investigator.retrieval.KeywordAnalyzer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Language-level heuristics used by the mock model. Nothing here knows about a domain.
 */
final class TextHeuristics {

    /** Question and filler words that carry no topic. */
    private static final Set<String> FILLER = Set.of(
            "much", "many", "get", "got", "give", "tell", "know", "need", "please", "about", "any", "some",
            "am", "allowed", "able", "should", "could", "there", "us", "long", "often");

    /** Words that name a category without saying which item of it is meant. */
    static final Set<String> VAGUE = Set.of(
            "policy", "rule", "information", "detail", "thing", "stuff", "guideline", "topic", "general");

    private static final Pattern SENTENCE_END = Pattern.compile("(?<=[.!?;])\\s+");

    private static final Pattern QUANTITY = Pattern.compile(
            "(?i)(?:(?:INR|USD|EUR|GBP|\\$|₹)\\s?)?\\d[\\d,]*(?:\\.\\d+)?"
                    + "(?:\\s?(?:%|percent|calendar days|working days|days?|weeks?|months?|years?|hours?))?");

    private static final Pattern NEGATION = Pattern.compile(
            "(?i)\\b(not|no|never|cannot|can't|isn't|aren't|won't|doesn't|don't|ineligible|without)\\b");

    private static final Pattern CONDITION_MARKER = Pattern.compile(
            "(?i)\\b(only|except|unless|provided that|subject to)\\b");

    private TextHeuristics() {
    }

    record Sentence(int start, int end, String text) {
    }

    /** Sentences of a passage as verbatim spans, skipping headings and blank lines. */
    static List<Sentence> sentences(String text) {
        List<Sentence> result = new ArrayList<>();
        int lineStart = 0;
        while (lineStart <= text.length()) {
            int lineEnd = text.indexOf('\n', lineStart);
            if (lineEnd < 0) {
                lineEnd = text.length();
            }
            String line = text.substring(lineStart, lineEnd);
            if (!line.isBlank() && !line.stripLeading().startsWith("#")) {
                Matcher m = SENTENCE_END.matcher(line);
                int s = 0;
                while (m.find()) {
                    add(result, text, lineStart + s, lineStart + m.start());
                    s = m.end();
                }
                add(result, text, lineStart + s, lineEnd);
            }
            lineStart = lineEnd + 1;
        }
        return result;
    }

    private static void add(List<Sentence> out, String text, int start, int end) {
        while (start < end && Character.isWhitespace(text.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(text.charAt(end - 1))) {
            end--;
        }
        if (end > start) {
            out.add(new Sentence(start, end, text.substring(start, end)));
        }
    }

    /** Topic-bearing terms of a text (keyword terms minus question/filler words). */
    static Set<String> contentTerms(String text) {
        Set<String> terms = new LinkedHashSet<>(KeywordAnalyzer.terms(text));
        terms.removeAll(FILLER);
        return terms;
    }

    static List<String> quantities(String text) {
        List<String> result = new ArrayList<>();
        Matcher m = QUANTITY.matcher(text);
        while (m.find()) {
            result.add(m.group().trim());
        }
        return result;
    }

    /** Normalized form used to compare values: lower case, no spaces or thousands separators. */
    static String normalizeValue(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT).replaceAll("[\\s,]", "");
    }

    /** Numbers (digits only) contained in a text, for value matching. */
    static List<String> numbers(String text) {
        List<String> result = new ArrayList<>();
        Matcher m = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?").matcher(text);
        while (m.find()) {
            result.add(m.group().replace(",", ""));
        }
        return result;
    }

    static boolean hasNegation(String text) {
        return NEGATION.matcher(text).find();
    }

    static boolean hasConditionMarker(String text) {
        return CONDITION_MARKER.matcher(text).find();
    }

    /** Fraction of {@code required} terms that appear in {@code available}. */
    static double coverage(Set<String> required, Set<String> available) {
        if (required.isEmpty()) {
            return 0;
        }
        long hit = required.stream().filter(available::contains).count();
        return (double) hit / required.size();
    }
}
