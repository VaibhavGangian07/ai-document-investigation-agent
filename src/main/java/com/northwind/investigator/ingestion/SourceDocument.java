package com.northwind.investigator.ingestion;

import com.northwind.investigator.document.Classification;

import java.time.LocalDate;
import java.util.List;

/**
 * A parsed source file: generic metadata from the front-matter plus the normalized body.
 * Line endings in {@code body} are always {@code \n}, so character offsets are stable
 * regardless of how the file was checked out.
 */
public record SourceDocument(
        String id,
        String title,
        String version,
        Classification classification,
        int authority,
        List<String> scopeTags,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        List<String> supersedes,
        String sourceName,
        String body) {
}
