package com.northwind.investigator.investigation;

/**
 * Embedding or search failed. Not retried: the investigation fails closed.
 */
public class RetrievalUnavailableException extends RuntimeException {

    public RetrievalUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
