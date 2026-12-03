package com.northwind.investigator.ingestion;

/**
 * A source document or the document collection is invalid (bad front-matter,
 * duplicate ids, references to unknown documents, ...).
 */
public class DocumentValidationException extends RuntimeException {

    public DocumentValidationException(String message) {
        super(message);
    }
}
