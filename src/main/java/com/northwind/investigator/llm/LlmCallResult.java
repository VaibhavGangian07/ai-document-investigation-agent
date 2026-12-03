package com.northwind.investigator.llm;

/**
 * A successful, structurally valid LLM result plus the call details for the audit trace.
 *
 * @param attempts   number of attempts made (1 = no retry)
 * @param durationMs total time including retries and rate-limit waits
 */
public record LlmCallResult<T>(T value, LlmOperation operation, String provider, int attempts, long durationMs) {
}
