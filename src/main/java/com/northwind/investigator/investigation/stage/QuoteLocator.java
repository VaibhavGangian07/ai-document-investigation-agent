package com.northwind.investigator.investigation.stage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic text checks shared by grounding (⑦) and claim validation (⑪a).
 */
public final class QuoteLocator {

    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");

    private QuoteLocator() {
    }

    /** Where a quote occurs in a text; offsets are relative to that text. */
    public record Span(int start, int end) {
    }

    /**
     * Finds {@code quote} verbatim in {@code text}, treating any run of whitespace as equal
     * (so line breaks inside a quote still match). Case and punctuation must match exactly.
     */
    public static Optional<Span> find(String text, String quote) {
        if (text == null || quote == null || quote.isBlank()) {
            return Optional.empty();
        }
        String regex = java.util.Arrays.stream(quote.strip().split("\\s+"))
                .map(Pattern::quote)
                .collect(Collectors.joining("\\s+"));
        Matcher m = Pattern.compile(regex).matcher(text);
        return m.find() ? Optional.of(new Span(m.start(), m.end())) : Optional.empty();
    }

    /** Numbers in a text without thousands separators, e.g. {@code "INR 1,000"} gives {@code ["1000"]}. */
    public static List<String> numbers(String text) {
        List<String> result = new ArrayList<>();
        if (text == null) {
            return result;
        }
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            result.add(m.group().replace(",", ""));
        }
        return result;
    }

    /** Numbers in {@code text} that do not occur in {@code source}. */
    public static List<String> numbersMissingFrom(String text, String source) {
        List<String> available = numbers(source);
        return numbers(text).stream().filter(n -> !available.contains(n)).distinct().toList();
    }

    /**
     * Whether a stated value is backed by a quote: every number in the value occurs in the quote,
     * and a value without numbers occurs in the quote as text (case and whitespace ignored).
     */
    public static boolean valueInQuote(String value, String quote) {
        if (value == null || value.isBlank()) {
            return true;
        }
        List<String> valueNumbers = numbers(value);
        if (!valueNumbers.isEmpty()) {
            return numbersMissingFrom(value, quote).isEmpty();
        }
        return normalize(quote).contains(normalize(value));
    }

    private static String normalize(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }
}
