package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.document.Classification;
import com.northwind.investigator.llm.contract.Understanding.RequiredInformation;
import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/** Builders for stage tests. */
final class Fixtures {

    static final RequiredInformation R1 = new RequiredInformation("R1", "carry-forward limit");
    static final RequiredInformation R2 = new RequiredInformation("R2", "applies during notice period");

    private Fixtures() {
    }

    static RetrievedChunk chunk(String chunkId, String documentId, String text) {
        return chunk(chunkId, documentId, Classification.PUBLIC, text, 1000, 3, Set.of("global"), null, null, Set.of());
    }

    static RetrievedChunk chunk(String chunkId, String documentId, Classification classification, String text,
                                int startOffset, int authority, Set<String> scope, LocalDate from, LocalDate to,
                                Set<String> supersedes) {
        return new RetrievedChunk(1, chunkId, documentId, documentId + " title", "1.0", classification, authority,
                scope, from, to, supersedes, "Chunk heading", startOffset, startOffset + text.length(), text,
                0.5, 1, 0.8, 1, 2.0);
    }

    static ScreenedPassage passage(RetrievedChunk chunk) {
        return new ScreenedPassage(chunk, chunk.text(), List.of());
    }

    static GroundedEvidence evidence(String id, String item, String value, RetrievedChunk chunk) {
        return new GroundedEvidence(id, item, "claim " + id, value, chunk.text(), chunk, chunk.startOffset(),
                chunk.endOffset(), "Section");
    }
}
