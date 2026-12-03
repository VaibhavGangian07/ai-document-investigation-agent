package com.northwind.investigator.document;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown headings of a text by position. Used for chunk headings at ingestion time and for
 * the section of a citation, which is taken from the quote's position rather than the chunk start.
 */
public final class MarkdownHeadings {

    private static final Pattern HEADING = Pattern.compile("(?m)^#{1,6}\\s+(.+?)\\s*#*\\s*$");

    private MarkdownHeadings() {
    }

    /** Heading titles keyed by the offset where the heading line starts. */
    public static TreeMap<Integer, String> of(String text) {
        TreeMap<Integer, String> headings = new TreeMap<>();
        Matcher m = HEADING.matcher(text);
        while (m.find()) {
            headings.put(m.start(), m.group(1));
        }
        return headings;
    }

    /** The nearest heading at or before {@code offset}, or {@code fallback} if there is none. */
    public static String at(String text, int offset, String fallback) {
        Map.Entry<Integer, String> heading = of(text).floorEntry(offset);
        return heading == null ? fallback : heading.getValue();
    }
}
