package com.northwind.investigator.llm;

/** The workflow stage an LLM call belongs to; recorded in the audit trace. */
public enum LlmOperation {
    QUERY_UNDERSTANDING,
    EVIDENCE_EXTRACTION,
    EVIDENCE_COMPARISON,
    ANSWER_COMPOSITION,
    SEMANTIC_VALIDATION
}
