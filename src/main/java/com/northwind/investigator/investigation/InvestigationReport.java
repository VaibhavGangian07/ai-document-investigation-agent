package com.northwind.investigator.investigation;

import com.northwind.investigator.llm.contract.Comparison.ItemStatus;

import java.time.LocalDate;
import java.util.List;

/**
 * The result of an investigation, or of its latest round when paused for clarification.
 * Everything shown as an answer is built from claims with verified citations; evidence
 * quotes are exact text from the source documents.
 *
 * @param status                 processing state; FINISHED whenever a report exists
 * @param resumable              true while the investigation waits for the user's clarification
 * @param clarifications         the user's clarifications so far, verbatim
 * @param conclusion             the conclusion, or why one cannot be established (written by Java)
 * @param answer                 the conclusion as individual cited claims (COMPLETED only)
 * @param requiredInformation    each item the question needs, its state and the verified evidence for it
 * @param conflicts              disagreements between sources, how they were or were not resolved
 * @param gaps                   required information that could not be established
 * @param clarificationQuestions what the user should specify (CLARIFICATION_REQUIRED only)
 * @param excludedSources        passages excluded by content screening
 * @param rejectedClaims         draft statements removed by final validation, and why (their text is not shown)
 */
public record InvestigationReport(
        String investigationId,
        ProcessingState status,
        InvestigationOutcome outcome,
        boolean resumable,
        String question,
        List<String> clarifications,
        int clarificationRounds,
        int maxClarificationRounds,
        LocalDate asOf,
        String conclusion,
        List<AnswerClaim> answer,
        List<RequiredItem> requiredInformation,
        List<ConflictSummary> conflicts,
        List<String> gaps,
        List<String> clarificationQuestions,
        String nextAction,
        List<ExcludedSource> excludedSources,
        List<RejectedClaim> rejectedClaims) {

    public record AnswerClaim(String claimId, String requiredItemId, String text, List<SourceCitation> citations) {
    }

    /**
     * @param startOffset character offset of the quote in the source document (null if the quote was not found)
     * @param section     the document section the quote is in
     */
    public record SourceCitation(String chunkId, String documentId, String documentTitle, String documentVersion,
                                 String section, String quote, Integer startOffset, Integer endOffset) {
    }

    public record RequiredItem(String id, String description, ItemStatus status, String condition,
                               List<SourceCitation> evidence) {
    }

    /**
     * @param material  whether the conflict affects the answer (involves the item's supporting evidence)
     * @param basis     what the resolution rests on, e.g. {@code metadata:supersedes (HB-V4)}
     */
    public record ConflictSummary(String requiredItemId, boolean resolved, boolean material,
                                  List<SourceCitation> sources, SourceCitation prevailing,
                                  List<String> basis, String explanation) {
    }

    public record ExcludedSource(String chunkId, String documentId, String reason) {
    }

    /**
     * @param check       CLAIM_VALIDATION (deterministic, ⑪a) or SEMANTIC_VALIDATION (⑪b)
     * @param reason      the rejection reason or final verdict, e.g. {@code CONTRADICTED}
     * @param source      for a contradicted claim: the cited source that contradicts it
     */
    public record RejectedClaim(String claimId, String requiredItemId, String check, String reason,
                                String explanation, SourceCitation source) {
    }
}
