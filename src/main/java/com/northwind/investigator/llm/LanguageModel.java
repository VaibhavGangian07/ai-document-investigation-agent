package com.northwind.investigator.llm;

import com.northwind.investigator.llm.contract.ClaimValidation;
import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.llm.contract.Extraction;
import com.northwind.investigator.llm.contract.Understanding;

/**
 * The language-model operations the investigation workflow uses. Implementations
 * (deterministic mock, real providers) return structured results; they never decide
 * the investigation outcome, which is always made in Java.
 * <p>
 * Callers go through {@link LlmGateway}, which adds rate limiting, timeouts, retries
 * and structural validation of every result.
 */
public interface LanguageModel {

    /** Provider name, e.g. {@code mock}; recorded in the audit trace. */
    String name();

    Understanding.Result understand(Understanding.Request request);

    Extraction.Result extract(Extraction.Request request);

    Comparison.Result compare(Comparison.Request request);

    Composition.Result compose(Composition.Request request);

    ClaimValidation.Result validateClaims(ClaimValidation.Request request);

    /**
     * Registers an implementation under a provider name; the configured
     * {@code investigator.llm.provider} selects one at startup.
     */
    interface Provider {
        String name();

        LanguageModel create();
    }
}
