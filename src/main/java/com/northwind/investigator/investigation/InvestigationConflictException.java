package com.northwind.investigator.investigation;

/**
 * The investigation cannot be resumed (HTTP 409): it is not awaiting clarification,
 * another clarification is already being processed, or the clarification limit was reached.
 * The message is safe to show to the client.
 */
public class InvestigationConflictException extends RuntimeException {

    public InvestigationConflictException(String message) {
        super(message);
    }
}
