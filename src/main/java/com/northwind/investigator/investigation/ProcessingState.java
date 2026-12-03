package com.northwind.investigator.investigation;

/**
 * Where an investigation is in its lifecycle, independent of its outcome.
 */
public enum ProcessingState {
    /** Stages are still running. */
    IN_PROGRESS,
    /** Ran to the end and has an {@link InvestigationOutcome}. */
    FINISHED,
    /** Refused by safety screening (HTTP 422); no outcome. */
    REFUSED,
    /** A stage failed (AI, retrieval, database or unexpected error); no outcome, partial trace kept. */
    ERROR
}
