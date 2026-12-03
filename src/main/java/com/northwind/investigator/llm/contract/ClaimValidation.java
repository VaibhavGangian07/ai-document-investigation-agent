package com.northwind.investigator.llm.contract;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * Stage: semantic claim validation. The validator sees only each claim and the text
 * of its validated citations; no earlier reasoning, to avoid confirmation bias.
 */
public final class ClaimValidation {

    private ClaimValidation() {
    }

    public record Request(List<ClaimToValidate> claims) {
    }

    public record ClaimToValidate(String claimId, String text, List<CitedPassage> citedPassages) {
    }

    public record CitedPassage(String chunkId, String text) {
    }

    public record Result(@NotNull List<@Valid @NotNull Verdict> verdicts) {
    }

    /**
     * @param evidenceSpan verbatim text from {@code chunkId} the verdict relies on (checked by Java)
     */
    public record Verdict(@NotBlank String claimId,
                          @NotNull VerdictType verdict,
                          String evidenceSpan,
                          String chunkId,
                          @NotNull ReasonCode reasonCode,
                          String reason) {
    }

    public enum VerdictType {
        SUPPORTED,
        CONTRADICTED,
        NOT_SUPPORTED
    }

    /** Explains a verdict for the trace and the response; never changes the decision. */
    public enum ReasonCode {
        NONE,
        CONTRADICTION,
        MISSING_CONDITION,
        UNSUPPORTED_INFERENCE,
        VALUE_MISMATCH
    }
}
