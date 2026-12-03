package com.northwind.investigator.investigation;

/**
 * The three possible outcomes of an investigation that ran to the end. Failures and
 * refusals are not outcomes: they are processing states (see {@link ProcessingState}).
 */
public enum InvestigationOutcome {
    /** Every required information item is supported by validated, cited evidence. */
    COMPLETED,
    /** A required item has no evidence, or an unresolved conflict that matters to the answer. */
    INSUFFICIENT_EVIDENCE,
    /** The question, or the answer, depends on something the user has to specify. */
    CLARIFICATION_REQUIRED
}
