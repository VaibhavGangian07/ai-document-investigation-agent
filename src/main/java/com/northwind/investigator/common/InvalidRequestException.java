package com.northwind.investigator.common;

/**
 * The client sent a request that is well-formed but not acceptable (HTTP 400).
 * The message is safe to return to the client.
 */
public class InvalidRequestException extends RuntimeException {

    public InvalidRequestException(String message) {
        super(message);
    }
}
