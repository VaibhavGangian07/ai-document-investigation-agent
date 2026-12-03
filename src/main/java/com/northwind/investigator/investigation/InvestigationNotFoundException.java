package com.northwind.investigator.investigation;

/** No investigation with the given id exists (HTTP 404). */
public class InvestigationNotFoundException extends RuntimeException {

    public InvestigationNotFoundException(String id) {
        super("Investigation " + id + " was not found.");
    }
}
