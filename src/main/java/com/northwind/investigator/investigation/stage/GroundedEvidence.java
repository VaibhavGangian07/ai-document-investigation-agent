package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;

/**
 * An extracted fact that passed deterministic grounding. The quote is the exact text
 * found in the chunk; offsets are character offsets in the source document.
 *
 * @param section the document section the quote is in (from the quote's position)
 */
public record GroundedEvidence(
        String evidenceId,
        String requiredItemId,
        String claim,
        String value,
        String quote,
        RetrievedChunk chunk,
        int quoteStart,
        int quoteEnd,
        String section) {

    public String chunkId() {
        return chunk.chunkId();
    }

    public String documentId() {
        return chunk.documentId();
    }

    public Comparison.SourceMetadata source() {
        return new Comparison.SourceMetadata(chunk.documentId(), chunk.documentTitle(), chunk.documentVersion(),
                chunk.authority(), chunk.scopeTags(), chunk.effectiveFrom(), chunk.effectiveTo(), chunk.supersedes());
    }

    public Comparison.Evidence toComparisonEvidence() {
        return new Comparison.Evidence(evidenceId, requiredItemId, claim, value, quote, chunk.chunkId(), source());
    }
}
