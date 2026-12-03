package com.northwind.investigator.investigation.trace;

/**
 * Investigation stages as recorded in the audit trace. Stage ① (authentication and
 * authorization) happens in the security filter chain before an investigation exists.
 */
public enum Stage {
    INPUT_VALIDATION("②"),
    SAFETY_SCREENING("③"),
    QUERY_UNDERSTANDING("④"),
    RETRIEVAL("⑤"),
    CONTENT_SCREENING("⑥"),
    EVIDENCE_EXTRACTION("⑦"),
    EVIDENCE_GROUNDING("⑦"),
    EVIDENCE_COMPARISON("⑧"),
    COMPARISON_VERIFICATION("⑧"),
    SUFFICIENCY("⑨"),
    ANSWER_COMPOSITION("⑩");

    private final String step;

    Stage(String step) {
        this.step = step;
    }

    /** The step number in the architecture diagram. */
    public String step() {
        return step;
    }
}
