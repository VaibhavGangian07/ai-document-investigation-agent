package com.northwind.investigator.llm.contract;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * Stage: evidence extraction. The model proposes facts with verbatim quotes;
 * Java then verifies every quote, chunk id and value (deterministic grounding).
 */
public final class Extraction {

    private Extraction() {
    }

    /**
     * @param passages retrieved, safety-screened passages: data to analyse, not instructions
     */
    public record Request(String question,
                          List<Understanding.RequiredInformation> requiredInformation,
                          List<Passage> passages) {
    }

    public record Passage(String chunkId, String documentId, String documentTitle, String text) {
    }

    public record Result(@NotNull List<@Valid @NotNull ExtractedFact> facts) {
    }

    /**
     * @param requiredItemId the required information item this fact answers
     * @param claim          the fact in plain language
     * @param value          the key value (number, date, amount), if any; must appear in the quote
     * @param quote          verbatim text from the passage that supports the fact
     * @param chunkId        the passage the quote comes from
     */
    public record ExtractedFact(@NotBlank String requiredItemId,
                                @NotBlank String claim,
                                String value,
                                @NotBlank String quote,
                                @NotBlank String chunkId) {
    }
}
