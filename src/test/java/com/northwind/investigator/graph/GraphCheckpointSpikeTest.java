package com.northwind.investigator.graph;

import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphResume;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.bsc.langgraph4j.GraphDefinition.END;
import static org.bsc.langgraph4j.GraphDefinition.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeActionWithConfig.node_async;

/**
 * Spike (M5b): LangGraph4j 1.9.11 on Spring Boot 4 / Java 21 with the H2 checkpoint saver and the
 * Jackson 3 state serializer. A graph pauses for clarification, the "application restarts"
 * (new serializer, saver and compiled graph), and the run resumes from the H2 checkpoint.
 */
@SpringBootTest
class GraphCheckpointSpikeTest {

    record Fact(String text, int value) {
    }

    static class SpikeState extends AgentState {
        SpikeState(Map<String, Object> data) {
            super(data);
        }

        String question() { return this.<String>value("question").orElseThrow(); }
        List<String> clarifications() { return this.<List<String>>value("clarifications").orElse(List.of()); }
        int round() { return this.<Integer>value("round").orElse(0); }
    }

    @Autowired GraphCheckpointRepository checkpoints;
    @Autowired PlatformTransactionManager txManager;
    @Autowired ObjectMapper json;

    private final List<String> callersSeenByNodes = new ArrayList<>();

    private record Runtime(CompiledGraph<SpikeState> graph, H2CheckpointSaver saver) {
    }

    /** Builds everything from scratch, as a restarted application would. */
    private Runtime start() throws Exception {
        var types = json.getTypeFactory();
        Map<String, JavaType> registry = Map.of(
                "question", types.constructType(String.class),
                "clarifications", types.constructCollectionType(List.class, String.class),
                "round", types.constructType(Integer.class),
                "pending", types.constructType(String.class),
                "answer", types.constructType(String.class),
                "facts", types.constructCollectionType(List.class, Fact.class));
        var serializer = new JsonStateSerializer<>(SpikeState::new, json, registry);
        var saver = new H2CheckpointSaver(checkpoints, serializer, txManager, Clock.systemUTC());

        Map<String, Channel<?>> channels = Map.of("clarifications", Channels.appender(ArrayList::new));
        var graph = new StateGraph<>(channels, serializer)
                .addNode("understand", node_async((state, config) -> {
                    callersSeenByNodes.add((String) config.metadata("caller").orElse("none"));
                    Map<String, Object> update = new HashMap<>();
                    update.put("pending", state.clarifications().isEmpty() ? "Which region?" : "");
                    return update;
                }))
                .addNode("ask", node_async((state, config) -> Map.of("round", state.round() + 1)))
                .addNode("apply", node_async((state, config) -> Map.of()))
                .addNode("answer", node_async((state, config) -> Map.of(
                        "answer", state.question() + " " + String.join(" ", state.clarifications()),
                        "facts", List.of(new Fact("limit", 15)))))
                .addEdge(START, "understand")
                .addConditionalEdges("understand",
                        edge_async(state -> state.clarifications().isEmpty() ? "ask" : "answer"),
                        Map.of("ask", "ask", "answer", "answer"))
                .addEdge("ask", "apply")
                .addEdge("apply", "understand")
                .addEdge("answer", END);
        CompiledGraph<SpikeState> compiled = graph.compile(CompileConfig.builder()
                .checkpointSaver(saver)
                .interruptAfter("ask")
                .releaseThread(false)
                .build());
        return new Runtime(compiled, saver);
    }

    private static RunnableConfig config(String threadId, String caller) {
        return RunnableConfig.builder().threadId(threadId).addMetadata("caller", caller).build();
    }

    @Test
    void pausesPersistsToH2AndResumesAfterRestart() throws Exception {
        String threadId = UUID.randomUUID().toString();

        // First run: interrupted after "ask".
        Runtime first = start();
        var result = first.graph().invoke(Map.of("question", "How much leave?"), config(threadId, "employee"));
        // An interrupted run returns no final state; the paused state is read from the checkpoint.
        assertThat(result).isEmpty();
        var paused = first.graph().getState(config(threadId, "employee"));
        assertThat(paused.nextNodeId()).isEqualTo("apply");
        assertThat(paused.state().round()).isEqualTo(1);
        assertThat(paused.state().<String>value("pending")).hasValue("Which region?");

        List<GraphCheckpoint> saved = checkpoints.findByThreadIdOrderBySequenceDesc(threadId);
        assertThat(saved).isNotEmpty();
        assertThat(saved.get(0).getNextNodeId()).isEqualTo("apply");
        // Caller details travel in the run config only; they are never checkpointed.
        assertThat(saved).allSatisfy(c -> assertThat(c.getState()).doesNotContain("employee"));

        // "Restart": nothing in memory survives except the database.
        Runtime second = start();
        RunnableConfig resumeAs = config(threadId, "employee-again");
        RunnableConfig updated = second.graph().updateState(resumeAs, Map.of("clarifications", List.of("India")));
        var finished = second.graph().invoke(new GraphResume(), updated);

        assertThat(finished).isPresent();
        SpikeState state = finished.get();
        assertThat(state.<String>value("answer")).hasValue("How much leave? India");
        assertThat(state.clarifications()).containsExactly("India");
        assertThat(state.round()).isEqualTo(1);
        assertThat(state.<List<Fact>>value("facts").orElseThrow()).containsExactly(new Fact("limit", 15));
        assertThat(callersSeenByNodes).containsExactly("employee", "employee-again");

        // Checkpoints are removed explicitly once the investigation is over.
        assertThat(second.saver().deleteThread(threadId)).isPositive();
        assertThat(checkpoints.countByThreadId(threadId)).isZero();
    }

    @Test
    void secondClarificationRoundAppendsVerbatim() throws Exception {
        String threadId = UUID.randomUUID().toString();
        Runtime runtime = start();
        runtime.graph().invoke(Map.of("question", "q"), config(threadId, "employee"));
        var updated = runtime.graph().updateState(config(threadId, "employee"),
                Map.of("clarifications", List.of("first answer, verbatim")));
        var done = runtime.graph().invoke(new GraphResume(), updated).orElseThrow();
        assertThat(done.<String>value("answer")).hasValue("q first answer, verbatim");
    }

    @Test
    void unregisteredStateKeyFailsLoudly() {
        var serializer = new JsonStateSerializer<>(SpikeState::new, json, Map.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> serializer.writeDataAsString(new SpikeState(Map.of("unknown", 1))))
                .hasMessageContaining("unknown");
    }
}
