package com.northwind.investigator.investigation.trace;

/**
 * Investigation stages as recorded in the audit trace, with the graph node that runs each.
 * Stage ① (authentication and authorization) happens in the security filter chain; input
 * validation and resumption are recorded by the service around the graph.
 */
public enum Stage {
    INPUT_VALIDATION("②", "service"),
    CLARIFICATION_RECEIVED("HITL", "service"),
    SAFETY_SCREENING("③", "safety_screen"),
    QUERY_UNDERSTANDING("④", "understand_query"),
    RETRIEVAL("⑤", "retrieve"),
    CONTENT_SCREENING("⑥", "screen_content"),
    EVIDENCE_EXTRACTION("⑦", "extract_evidence"),
    EVIDENCE_GROUNDING("⑦", "ground_evidence"),
    EVIDENCE_COMPARISON("⑧", "compare_evidence"),
    COMPARISON_VERIFICATION("⑧", "compare_evidence"),
    SUFFICIENCY("⑨", "assess_sufficiency"),
    ANSWER_COMPOSITION("⑩", "compose_answer"),
    CLARIFICATION_REQUESTED("HITL", "request_clarification"),
    CLARIFICATION_APPLIED("HITL", "apply_clarification"),
    CLAIM_VALIDATION("⑪a", "validate_claims"),
    SEMANTIC_VALIDATION("⑪b", "validate_semantics"),
    DECISION("⑫", "decide");

    private final String step;
    private final String node;

    Stage(String step, String node) {
        this.step = step;
        this.node = node;
    }

    /** The step in the architecture diagram. */
    public String step() {
        return step;
    }

    /** The graph node (or {@code service}) that records this stage. */
    public String node() {
        return node;
    }
}
