package com.northwind.investigator.llm;

/**
 * An LLM call could not produce a usable result, after retries. The investigation
 * must stop (fail closed); it is never turned into an investigation outcome.
 */
public class LlmException extends RuntimeException {

    public enum Kind {
        /** The call did not finish within the configured timeout. */
        TIMEOUT,
        /** The response was missing, unparseable or structurally invalid. */
        INVALID_RESPONSE,
        /** The provider failed, or the rate limit could not be honoured in time. */
        UNAVAILABLE
    }

    private final Kind kind;
    private final LlmOperation operation;
    private final int attempts;

    public LlmException(Kind kind, LlmOperation operation, int attempts, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.operation = operation;
        this.attempts = attempts;
    }

    public Kind kind() { return kind; }
    public LlmOperation operation() { return operation; }
    public int attempts() { return attempts; }
}
