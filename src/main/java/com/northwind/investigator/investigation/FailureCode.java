package com.northwind.investigator.investigation;

import com.northwind.investigator.llm.LlmException;
import org.springframework.dao.DataAccessException;

/**
 * Why an investigation stopped with {@link ProcessingState#ERROR}. Also the {@code code}
 * of the error response returned to the client.
 */
public enum FailureCode {
    AI_UNAVAILABLE,
    AI_INVALID_RESPONSE,
    RETRIEVAL_UNAVAILABLE,
    PERSISTENCE_UNAVAILABLE,
    INTERNAL_ERROR;

    public static FailureCode of(Throwable failure) {
        if (failure instanceof LlmException llm) {
            return llm.kind() == LlmException.Kind.INVALID_RESPONSE ? AI_INVALID_RESPONSE : AI_UNAVAILABLE;
        }
        if (failure instanceof RetrievalUnavailableException) {
            return RETRIEVAL_UNAVAILABLE;
        }
        if (failure instanceof DataAccessException) {
            return PERSISTENCE_UNAVAILABLE;
        }
        return INTERNAL_ERROR;
    }
}
