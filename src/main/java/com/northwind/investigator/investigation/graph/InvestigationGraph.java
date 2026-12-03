package com.northwind.investigator.investigation.graph;

import com.northwind.investigator.graph.GraphCheckpointRepository;
import com.northwind.investigator.graph.H2CheckpointSaver;
import com.northwind.investigator.graph.JsonStateSerializer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphRepresentation;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.NodeActionWithConfig;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.Map;

import static com.northwind.investigator.investigation.graph.InvestigationNodes.CLARIFICATION_LIMIT;
import static com.northwind.investigator.investigation.graph.InvestigationNodes.CLARIFY;
import static com.northwind.investigator.investigation.graph.InvestigationNodes.CONTINUE;
import static com.northwind.investigator.investigation.graph.InvestigationNodes.DECIDE;
import static com.northwind.investigator.investigation.graph.InvestigationNodes.REFUSED;
import static org.bsc.langgraph4j.GraphDefinition.END;
import static org.bsc.langgraph4j.GraphDefinition.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeActionWithConfig.node_async;

/**
 * The investigation workflow as a LangGraph4j graph, compiled once.
 * <pre>
 * START → safety_screen → understand_query → retrieve → screen_content → extract_evidence
 *       → ground_evidence → compare_evidence → assess_sufficiency → compose_answer
 *       → validate_claims (⑪a) → validate_semantics (⑪b) → decide (⑫) → END
 * branches: unsafe → END · ambiguous / condition-dependent → request_clarification ⏸
 *           → apply_clarification → safety_screen · nothing usable / insufficient / limit → decide
 * </pre>
 * The graph is interrupted after {@code request_clarification}; a clarification resumes it from
 * the H2 checkpoint. Conditional edges only read the route a node chose and justified.
 */
@Component
public class InvestigationGraph {

    public static final String SAFETY_SCREEN = "safety_screen";
    public static final String UNDERSTAND_QUERY = "understand_query";
    public static final String RETRIEVE = "retrieve";
    public static final String SCREEN_CONTENT = "screen_content";
    public static final String EXTRACT_EVIDENCE = "extract_evidence";
    public static final String GROUND_EVIDENCE = "ground_evidence";
    public static final String COMPARE_EVIDENCE = "compare_evidence";
    public static final String ASSESS_SUFFICIENCY = "assess_sufficiency";
    public static final String COMPOSE_ANSWER = "compose_answer";
    public static final String VALIDATE_CLAIMS = "validate_claims";
    public static final String VALIDATE_SEMANTICS = "validate_semantics";
    public static final String REQUEST_CLARIFICATION = "request_clarification";
    public static final String APPLY_CLARIFICATION = "apply_clarification";
    public static final String DECIDE_NODE = "decide";

    private final CompiledGraph<InvestigationState> graph;
    private final H2CheckpointSaver saver;

    public InvestigationGraph(InvestigationNodes nodes, GraphCheckpointRepository checkpoints,
                              PlatformTransactionManager txManager, ObjectMapper json, Clock clock,
                              MeterRegistry meters) throws GraphStateException {
        var serializer = new JsonStateSerializer<>(InvestigationState::new, json,
                InvestigationState.types(json.getTypeFactory()));
        this.saver = new H2CheckpointSaver(checkpoints, serializer, txManager, clock);

        var g = new StateGraph<>(InvestigationState.channels(), serializer);
        add(g, meters, SAFETY_SCREEN, nodes::safetyScreen);
        add(g, meters, UNDERSTAND_QUERY, nodes::understandQuery);
        add(g, meters, RETRIEVE, nodes::retrieve);
        add(g, meters, SCREEN_CONTENT, nodes::screenContent);
        add(g, meters, EXTRACT_EVIDENCE, nodes::extractEvidence);
        add(g, meters, GROUND_EVIDENCE, nodes::groundEvidence);
        add(g, meters, COMPARE_EVIDENCE, nodes::compareEvidence);
        add(g, meters, ASSESS_SUFFICIENCY, nodes::assessSufficiency);
        add(g, meters, COMPOSE_ANSWER, nodes::composeAnswer);
        add(g, meters, VALIDATE_CLAIMS, nodes::validateClaims);
        add(g, meters, VALIDATE_SEMANTICS, nodes::validateSemantics);
        add(g, meters, REQUEST_CLARIFICATION, nodes::requestClarification);
        add(g, meters, APPLY_CLARIFICATION, nodes::applyClarification);
        add(g, meters, DECIDE_NODE, nodes::decide);

        g.addEdge(START, SAFETY_SCREEN);
        route(g, SAFETY_SCREEN, Map.of(CONTINUE, UNDERSTAND_QUERY, REFUSED, END));
        route(g, UNDERSTAND_QUERY, Map.of(CONTINUE, RETRIEVE, CLARIFY, REQUEST_CLARIFICATION,
                CLARIFICATION_LIMIT, DECIDE_NODE, REFUSED, END));
        route(g, RETRIEVE, Map.of(CONTINUE, SCREEN_CONTENT, DECIDE, DECIDE_NODE));
        route(g, SCREEN_CONTENT, Map.of(CONTINUE, EXTRACT_EVIDENCE, DECIDE, DECIDE_NODE));
        g.addEdge(EXTRACT_EVIDENCE, GROUND_EVIDENCE);
        g.addEdge(GROUND_EVIDENCE, COMPARE_EVIDENCE);
        g.addEdge(COMPARE_EVIDENCE, ASSESS_SUFFICIENCY);
        route(g, ASSESS_SUFFICIENCY, Map.of(CONTINUE, COMPOSE_ANSWER, CLARIFY, REQUEST_CLARIFICATION,
                CLARIFICATION_LIMIT, DECIDE_NODE, DECIDE, DECIDE_NODE));
        // No answer reaches the decision without both validation stages.
        g.addEdge(COMPOSE_ANSWER, VALIDATE_CLAIMS);
        g.addEdge(VALIDATE_CLAIMS, VALIDATE_SEMANTICS);
        g.addEdge(VALIDATE_SEMANTICS, DECIDE_NODE);
        g.addEdge(REQUEST_CLARIFICATION, APPLY_CLARIFICATION);
        g.addEdge(APPLY_CLARIFICATION, SAFETY_SCREEN);
        g.addEdge(DECIDE_NODE, END);

        this.graph = g.compile(CompileConfig.builder()
                .checkpointSaver(saver)
                .interruptAfter(REQUEST_CLARIFICATION)
                // Checkpoints are deleted explicitly, once the final result and audit trail are saved.
                .releaseThread(false)
                .build());
    }

    public CompiledGraph<InvestigationState> compiled() {
        return graph;
    }

    public H2CheckpointSaver saver() {
        return saver;
    }

    /** The graph as a Mermaid diagram, for documentation. */
    public String mermaid() {
        return graph.getGraph(GraphRepresentation.Type.MERMAID, "Investigation", false).content();
    }

    private static void add(StateGraph<InvestigationState> g, MeterRegistry meters, String id,
                            NodeActionWithConfig<InvestigationState> action) throws GraphStateException {
        g.addNode(id, node_async((state, config) -> timed(meters, id, action, state, config)));
    }

    private static Map<String, Object> timed(MeterRegistry meters, String id,
                                             NodeActionWithConfig<InvestigationState> action,
                                             InvestigationState state, RunnableConfig config) throws Exception {
        Timer.Sample sample = Timer.start(meters);
        String outcome = "success";
        try {
            return action.apply(state, config);
        } catch (Exception | Error e) {
            outcome = "failure";
            throw e;
        } finally {
            sample.stop(meters.timer("investigator.graph.node", "node", id, "outcome", outcome));
        }
    }

    private static void route(StateGraph<InvestigationState> g, String from, Map<String, String> targets)
            throws GraphStateException {
        g.addConditionalEdges(from, edge_async(state -> state.route()
                .orElseThrow(() -> new IllegalStateException(from + " did not choose a route"))), targets);
    }
}
