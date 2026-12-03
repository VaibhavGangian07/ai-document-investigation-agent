package com.northwind.investigator.investigation;

import java.time.Instant;

/** Test access to package-private state changes of {@link Investigation}. */
public final class TestAccess {

    private TestAccess() {
    }

    public static void finish(Investigation investigation, boolean askedForClarification) {
        investigation.finish(askedForClarification ? InvestigationOutcome.CLARIFICATION_REQUIRED
                : InvestigationOutcome.COMPLETED, "{}", Instant.now());
    }
}
