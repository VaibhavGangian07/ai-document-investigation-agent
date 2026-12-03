package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;

import java.util.List;

/**
 * A retrieved chunk after content screening (⑥).
 *
 * @param text    the text shown to the model: the chunk with removed paragraphs replaced by a marker
 * @param removed ranges of the chunk text (relative to the chunk) that were removed; evidence quoted
 *                from them is rejected
 */
public record ScreenedPassage(RetrievedChunk chunk, String text, List<QuoteLocator.Span> removed) {

    public String chunkId() {
        return chunk.chunkId();
    }

    /** Whether a span of the chunk text overlaps a removed range. */
    public boolean overlapsRemoved(QuoteLocator.Span span) {
        return removed.stream().anyMatch(r -> span.start() < r.end() && r.start() < span.end());
    }
}
