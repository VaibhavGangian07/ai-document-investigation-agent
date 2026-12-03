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

    /** Classifies a failure; the graph engine may wrap it, so the whole cause chain is examined. */
    public static FailureCode of(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof LlmException llm) {
                return llm.kind() == LlmException.Kind.INVALID_RESPONSE ? AI_INVALID_RESPONSE : AI_UNAVAILABLE;
            }
            if (t instanceof RetrievalUnavailableException) {
                return RETRIEVAL_UNAVAILABLE;
            }
            if (t instanceof DataAccessException) {
                return PERSISTENCE_UNAVAILABLE;
            }
        }
        return INTERNAL_ERROR;
    }

    /** The innermost failure of a known kind, or the failure itself. */
    public static Throwable rootOf(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof LlmException || t instanceof RetrievalUnavailableException || t instanceof DataAccessException) {
                return t;
            }
        }
        return failure;
    }
}
