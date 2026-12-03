package com.northwind.investigator.ingestion;

import java.util.List;

/**
 * Splits a document body into chunks. Parameters are passed per call so a re-index
 * with different settings never requires changing the investigation workflow.
 */
public interface Chunker {

    List<ChunkSpan> chunk(String text, int sizeTokens, int overlapTokens);

    /**
     * One chunk: {@code text.substring(start, end)}, containing {@code tokenCount} tokens.
     */
    record ChunkSpan(int start, int end, int tokenCount) {
    }
}
