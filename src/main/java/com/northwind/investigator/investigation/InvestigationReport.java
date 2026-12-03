package com.northwind.investigator.investigation;

import com.northwind.investigator.llm.contract.Comparison.ItemStatus;

import java.time.LocalDate;
import java.util.List;

/**
 * The result of a finished investigation. Everything shown as an answer is built from
 * claims with verified citations; evidence quotes are exact text from the source documents.
 *
 * @param answer                 the conclusion as individual cited claims (COMPLETED only)
 * @param requiredInformation    each item the question needs, its state and the verified evidence for it
 * @param conflicts              disagreements between sources, how they were or were not resolved
 * @param gaps                   required information that could not be established
 * @param clarificationQuestions what the user should specify (CLARIFICATION_REQUIRED only)
 * @param excludedSources        passages excluded by content screening
 */
public record InvestigationReport(
        String investigationId,
        String followUpTo,
        String question,
        String clarification,
        LocalDate asOf,
        InvestigationOutcome outcome,
        List<AnswerClaim> answer,
        List<RequiredItem> requiredInformation,
        List<ConflictSummary> conflicts,
        List<String> gaps,
        List<String> clarificationQuestions,
        String nextAction,
        List<ExcludedSource> excludedSources) {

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
}
