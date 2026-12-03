package com.northwind.investigator.llm.contract;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * Stage: answer composition. The conclusion is a list of individual claims, each
 * with citations, so every statement can be validated on its own.
 */
public final class Composition {

    private Composition() {
    }

    public record Request(String question,
                          List<Understanding.RequiredInformation> requiredInformation,
                          List<Comparison.ItemAssessment> assessments,
                          List<Comparison.Evidence> evidence) {
    }

    /**
     * @param claims        the conclusion, one claim per statement
     * @param conflictNotes plain-language notes on resolved and unresolved conflicts
     * @param gaps          information that could not be found
     * @param nextAction    recommended next step for the user, if any
     */
    public record Result(@NotNull List<@Valid @NotNull Claim> claims,
                         @NotNull List<@NotBlank String> conflictNotes,
                         @NotNull List<@NotBlank String> gaps,
                         String nextAction) {
    }

    public record Claim(@NotBlank String claimId,
                        @NotBlank String requiredItemId,
                        @NotBlank String text,
                        @NotEmpty List<@Valid @NotNull Citation> citations) {
    }

    /** A citation names the chunk and the exact quoted text the claim relies on. */
    public record Citation(@NotBlank String chunkId, @NotBlank String quote) {
    }
}
