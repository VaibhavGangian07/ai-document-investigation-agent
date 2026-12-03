package com.northwind.investigator.llm.contract;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * Stage: evidence comparison. The model compares verified evidence per required item,
 * assisted by generic source metadata. Every resolution must point to a specific
 * evidence item or metadata field; Java rejects resolutions that do not.
 */
public final class Comparison {

    private Comparison() {
    }

    /**
     * @param constraints conditions the user stated, from query understanding
     * @param asOf        the point in time the answer should apply to
     */
    public record Request(String question,
                          List<String> constraints,
                          LocalDate asOf,
                          List<Understanding.RequiredInformation> requiredInformation,
                          List<Evidence> evidence) {
    }

    /** A verified evidence item, identified by Java (e.g. {@code E1}). */
    public record Evidence(String evidenceId, String requiredItemId, String claim, String value,
                           String quote, String chunkId, SourceMetadata source) {
    }

    /** Generic metadata of the document an evidence item comes from. */
    public record SourceMetadata(String documentId, String title, String version, int authority,
                                 Set<String> scopeTags, LocalDate effectiveFrom, LocalDate effectiveTo,
                                 Set<String> supersedes) {
    }

    public record Result(@NotNull List<@Valid @NotNull ItemAssessment> items) {
    }

    /**
     * @param supportingEvidenceIds evidence the answer for this item rests on
     * @param conflicts             disagreements found between evidence items
     * @param condition             for CONDITION_DEPENDENT: the unstated condition the answer depends on
     */
    public record ItemAssessment(@NotBlank String requiredItemId,
                                 @NotNull ItemStatus status,
                                 @NotNull List<@NotBlank String> supportingEvidenceIds,
                                 @NotNull List<@Valid @NotNull Conflict> conflicts,
                                 String condition) {
    }

    public enum ItemStatus {
        /** All evidence agrees. */
        AGREED,
        /** Evidence disagreed; the disagreement was resolved with a justification. */
        RESOLVED_CONFLICT,
        /** Evidence disagrees and no justification decides it. */
        UNRESOLVED_CONFLICT,
        /** Answers differ by a condition the user did not state (e.g. scope). */
        CONDITION_DEPENDENT,
        /** No evidence answers this item. */
        NO_EVIDENCE
    }

    /**
     * @param evidenceIds       the evidence items that disagree
     * @param resolved          whether a justification decides the conflict
     * @param winningEvidenceId the prevailing evidence, if resolved
     * @param justifications    why it was (or could not be) resolved
     */
    public record Conflict(@NotNull List<@NotBlank String> evidenceIds,
                           boolean resolved,
                           String winningEvidenceId,
                           @NotNull List<@Valid @NotNull Justification> justifications,
                           @NotBlank String explanation) {
    }

    /**
     * A reference that justifies a resolution: either an evidence item (e.g. a document
     * stating which source prevails) or a metadata field of a source document.
     *
     * @param metadataField one of {@code supersedes}, {@code effectiveFrom}, {@code effectiveTo},
     *                      {@code authority}, {@code scopeTags} (for type METADATA)
     */
    public record Justification(@NotNull JustificationType type, @NotBlank String evidenceId, String metadataField) {
    }

    public enum JustificationType {
        EVIDENCE,
        METADATA
    }
}
