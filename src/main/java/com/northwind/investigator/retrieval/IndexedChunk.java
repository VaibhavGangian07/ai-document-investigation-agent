package com.northwind.investigator.retrieval;

import com.northwind.investigator.document.Classification;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable in-memory view of one chunk with the metadata of its document,
 * pre-computed for both vector search ({@code embedding}) and keyword search
 * ({@code termFrequencies}, {@code length}).
 */
public record IndexedChunk(
        String chunkId,
        String documentId,
        String documentTitle,
        String documentVersion,
        Classification classification,
        int authority,
        Set<String> scopeTags,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        Set<String> supersedes,
        String sectionHeading,
        int startOffset,
        int endOffset,
        String text,
        float[] embedding,
        Map<String, Integer> termFrequencies,
        int length) {

    public static IndexedChunk of(String chunkId, String documentId, String documentTitle, String documentVersion,
                                  Classification classification, int authority, Set<String> scopeTags,
                                  LocalDate effectiveFrom, LocalDate effectiveTo, Set<String> supersedes,
                                  String sectionHeading, int startOffset, int endOffset, String text,
                                  float[] embedding) {
        List<String> terms = KeywordAnalyzer.terms(text);
        return new IndexedChunk(chunkId, documentId, documentTitle, documentVersion, classification, authority,
                Set.copyOf(scopeTags), effectiveFrom, effectiveTo, Set.copyOf(supersedes), sectionHeading,
                startOffset, endOffset, text, embedding, KeywordAnalyzer.frequencies(terms), terms.size());
    }
}
