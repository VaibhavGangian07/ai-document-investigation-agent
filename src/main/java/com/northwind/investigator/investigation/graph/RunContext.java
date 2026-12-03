package com.northwind.investigator.investigation.graph;

import com.northwind.investigator.investigation.trace.InvestigationTrace;
import com.northwind.investigator.security.AccessScope;
import org.bsc.langgraph4j.RunnableConfig;

/**
 * Per-run context handed to graph nodes through the run configuration. It is never checkpointed:
 * a resumed run is always authorized for, and traced on behalf of, the caller who resumed it.
 */
public record RunContext(AccessScope caller, InvestigationTrace trace) {

    static final String KEY = "investigation.run";

    public static RunContext of(RunnableConfig config) {
        return config.metadata(KEY).map(RunContext.class::cast)
                .orElseThrow(() -> new IllegalStateException("Graph run started without a RunContext"));
    }

    public RunnableConfig config(String investigationId) {
        return RunnableConfig.builder().threadId(investigationId).addMetadata(KEY, this).build();
    }
}
