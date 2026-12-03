package com.northwind.investigator.retrieval;

import com.northwind.investigator.document.Classification;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * Outcome of one retrieval pass, including the figures needed for the audit trace
 * and for retrieval evaluation.
 *
 * @param accessibleChunks  chunks searched after the access filter
 * @param vectorCandidates  chunks returned by vector search (after the similarity threshold)
 * @param keywordCandidates chunks returned by keyword search (matching at least one term)
 */
public record RetrievalResult(
        String query,
        int topK,
        int accessibleChunks,
        int vectorCandidates,
        int keywordCandidates,
        List<RetrievedChunk> chunks,
        long latencyMillis) {

    public boolean isEmpty() {
        return chunks.isEmpty();
    }

    /**
     * One ranked chunk with its document metadata and per-method ranks.
     *
     * @param rank 1-based rank after fusion
     */
    public record RetrievedChunk(
            int rank,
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
            double fusedScore,
            Integer vectorRank,
            Double vectorScore,
            Integer keywordRank,
            Double keywordScore) {
    }
}
