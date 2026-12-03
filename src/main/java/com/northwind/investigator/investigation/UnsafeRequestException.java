package com.northwind.investigator.investigation;

/**
 * The request was refused by safety screening (HTTP 422). The refusal is saved with
 * its trace and recorded as a security event before this is thrown.
 *
 * @see com.northwind.investigator.investigation.stage.RequestSafetyScreen
 */
public class UnsafeRequestException extends RuntimeException {

    private final String investigationId;
    private final String reasonCode;

    public UnsafeRequestException(String investigationId, String reasonCode, String message) {
        super(message);
        this.investigationId = investigationId;
        this.reasonCode = reasonCode;
    }

    public String investigationId() { return investigationId; }
    public String reasonCode() { return reasonCode; }
}
