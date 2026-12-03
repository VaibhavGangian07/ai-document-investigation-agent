package com.northwind.investigator.security.audit;

public enum SecurityEventType {
    /** Missing or invalid credentials (HTTP 401). */
    AUTHENTICATION_FAILED,
    /** Authenticated caller tried to access a resource outside their role (HTTP 403). */
    ACCESS_DENIED,
    /** A request was refused as unsafe by the safety screening (HTTP 422). */
    UNSAFE_REQUEST_REFUSED
}
