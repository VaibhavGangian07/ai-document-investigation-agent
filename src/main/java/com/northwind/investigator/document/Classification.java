package com.northwind.investigator.document;

/**
 * Access classification of a document. EMPLOYEE callers see PUBLIC documents only;
 * HR callers see PUBLIC and RESTRICTED documents.
 */
public enum Classification {
    PUBLIC,
    RESTRICTED
}
