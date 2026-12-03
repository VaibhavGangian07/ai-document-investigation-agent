package com.northwind.investigator.investigation.trace;

public enum TraceStatus {
    /** The stage finished and the investigation continues. */
    PASSED,
    /** The stage finished and ended the investigation, or this round of it, with an outcome. */
    STOPPED,
    /** The stage refused the request as unsafe. */
    REFUSED,
    /** The stage failed; the investigation stopped with an ERROR state. */
    FAILED
}
