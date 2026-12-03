package com.northwind.investigator.investigation;

import com.northwind.investigator.investigation.trace.Stage;

/**
 * A stage failed and the investigation stopped (fail closed). The investigation is saved
 * with {@link ProcessingState#ERROR} and its partial trace, if the database is reachable.
 * The message is safe to show to the client; the cause is for logs only.
 */
public class InvestigationFailedException extends RuntimeException {

    private final String investigationId;
    private final Stage stage;
    private final FailureCode code;
    private final boolean recorded;

    public InvestigationFailedException(String investigationId, Stage stage, FailureCode code, boolean recorded,
                                        Throwable cause) {
        super("Investigation failed at " + stage + ": " + code, cause);
        this.investigationId = investigationId;
        this.stage = stage;
        this.code = code;
        this.recorded = recorded;
    }

    public String investigationId() { return investigationId; }
    public Stage stage() { return stage; }
    public FailureCode code() { return code; }
    /** Whether the ERROR state and partial trace were saved. */
    public boolean recorded() { return recorded; }
}
