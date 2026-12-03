package com.northwind.investigator.ingestion;

import com.northwind.investigator.document.Classification;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Parses a markdown file with a YAML front-matter block:
 * <pre>
 * ---
 * id: HB-V4
 * title: Global Employee Handbook
 * version: "4.0"
 * classification: PUBLIC        # PUBLIC | RESTRICTED
 * authority: 3                  # 1..10, higher = more authoritative
 * scope: [global]               # free-text applicability tags
 * effective-from: 2025-04-01    # optional
 * effective-to:                 # optional
 * supersedes: [HB-V3]           # optional
 * ---
 * body...
 * </pre>
 * The metadata vocabulary is generic; nothing here is specific to a domain.
 */
@Component
public class DocumentParser {

    private static final Pattern ID_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Set<String> KNOWN_KEYS = Set.of(
            "id", "title", "version", "classification", "authority", "scope",
            "effective-from", "effective-to", "supersedes");
    static final int MIN_AUTHORITY = 1;
    static final int MAX_AUTHORITY = 10;

    public SourceDocument parse(String sourceName, String raw) {
        String text = normalize(raw);
        if (!text.startsWith("---\n")) {
            throw invalid(sourceName, "missing front-matter block starting with '---'");
        }
        int close = text.indexOf("\n---\n", 3);
        if (close < 0) {
            throw invalid(sourceName, "front-matter block is not closed with '---'");
        }
        String yaml = text.substring(4, close + 1);
        String body = stripLeadingBlankLines(text.substring(close + 5));

        Map<String, Object> meta = loadYaml(sourceName, yaml);
        for (String key : meta.keySet()) {
            if (!KNOWN_KEYS.contains(key)) {
                throw invalid(sourceName, "unknown front-matter field '" + key + "'");
            }
        }

        String id = requiredString(sourceName, meta, "id");
        if (!ID_PATTERN.matcher(id).matches()) {
            throw invalid(sourceName, "id '" + id + "' must match " + ID_PATTERN.pattern());
        }
        String title = requiredString(sourceName, meta, "title");
        String version = optionalString(meta, "version");
        Classification classification = parseClassification(sourceName, requiredString(sourceName, meta, "classification"));
        int authority = parseAuthority(sourceName, meta.get("authority"));
        List<String> scope = stringList(sourceName, meta, "scope");
        LocalDate from = date(sourceName, meta, "effective-from");
        LocalDate to = date(sourceName, meta, "effective-to");
        if (from != null && to != null && to.isBefore(from)) {
            throw invalid(sourceName, "effective-to is before effective-from");
        }
        List<String> supersedes = stringList(sourceName, meta, "supersedes");
        if (supersedes.contains(id)) {
            throw invalid(sourceName, "a document cannot supersede itself");
        }
        if (body.isBlank()) {
            throw invalid(sourceName, "document body is empty");
        }
        return new SourceDocument(id, title, version, classification, authority, scope,
                from, to, supersedes, sourceName, body);
    }

    /** Normalizes line endings and removes a byte-order mark so offsets are platform independent. */
    static String normalize(String raw) {
        String text = raw.startsWith("﻿") ? raw.substring(1) : raw;
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String stripLeadingBlankLines(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == '\n') {
            i++;
        }
        return s.substring(i);
    }

    private static Map<String, Object> loadYaml(String sourceName, String yaml) {
        try {
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
            if (!(loaded instanceof Map<?, ?> map)) {
                throw invalid(sourceName, "front-matter must be a YAML mapping");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> result = (Map<String, Object>) map;
            return result;
        } catch (YAMLException e) {
            throw invalid(sourceName, "front-matter is not valid YAML: " + e.getMessage());
        }
    }

    private static String requiredString(String sourceName, Map<String, Object> meta, String key) {
        String value = optionalString(meta, key);
        if (value == null || value.isBlank()) {
            throw invalid(sourceName, "missing required field '" + key + "'");
        }
        return value.trim();
    }

    private static String optionalString(Map<String, Object> meta, String key) {
        Object value = meta.get(key);
        return value == null ? null : value.toString();
    }

    private static Classification parseClassification(String sourceName, String value) {
        try {
            return Classification.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid(sourceName, "classification must be PUBLIC or RESTRICTED, was '" + value + "'");
        }
    }

    private static int parseAuthority(String sourceName, Object value) {
        if (!(value instanceof Integer authority)) {
            throw invalid(sourceName, "authority must be an integer between " + MIN_AUTHORITY + " and " + MAX_AUTHORITY);
        }
        if (authority < MIN_AUTHORITY || authority > MAX_AUTHORITY) {
            throw invalid(sourceName, "authority must be between " + MIN_AUTHORITY + " and " + MAX_AUTHORITY);
        }
        return authority;
    }

    private static List<String> stringList(String sourceName, Map<String, Object> meta, String key) {
        Object value = meta.get(key);
        if (value == null) {
            return List.of();
        }
        if (value instanceof Collection<?> items) {
            return items.stream().map(item -> {
                if (item == null || item.toString().isBlank()) {
                    throw invalid(sourceName, "'" + key + "' contains an empty value");
                }
                return item.toString().trim();
            }).distinct().toList();
        }
        return List.of(value.toString().trim());
    }

    private static LocalDate date(String sourceName, Map<String, Object> meta, String key) {
        Object value = meta.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Date d) { // SnakeYAML resolves unquoted ISO dates to java.util.Date (UTC)
            return d.toInstant().atZone(ZoneOffset.UTC).toLocalDate();
        }
        try {
            return LocalDate.parse(value.toString().trim());
        } catch (DateTimeParseException e) {
            throw invalid(sourceName, "'" + key + "' must be an ISO date (yyyy-MM-dd)");
        }
    }

    private static DocumentValidationException invalid(String sourceName, String message) {
        return new DocumentValidationException(sourceName + ": " + message);
    }
}
