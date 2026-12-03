package com.northwind.investigator.graph;

import org.bsc.langgraph4j.serializer.StateSerializer;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.AgentStateFactory;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Serializes graph state as readable JSON with Jackson 3 (LangGraph4j's bundled JSON
 * serializer targets Jackson 2, which this application does not use).
 * <p>
 * Every state key must be registered with its Java type, so deserialization restores the
 * exact records and collections the nodes work with. An unregistered key fails loudly
 * rather than being restored as an untyped map.
 */
public class JsonStateSerializer<S extends AgentState> extends StateSerializer<S> {

    private final ObjectMapper json;
    private final Map<String, JavaType> types;

    public JsonStateSerializer(AgentStateFactory<S> stateFactory, ObjectMapper json, Map<String, JavaType> types) {
        super(stateFactory);
        this.json = json;
        this.types = Map.copyOf(types);
    }

    @Override
    public String contentType() {
        return "application/json";
    }

    @Override
    public String writeDataAsString(S state) throws IOException {
        Map<String, Object> data = new LinkedHashMap<>();
        state.data().forEach((key, value) -> {
            if (!transientAttributeSet.contains(key)) {
                requireType(key);
                data.put(key, value);
            }
        });
        return json.writeValueAsString(data);
    }

    @Override
    public S readDataFromString(String string) throws IOException {
        JsonNode root = json.readTree(string);
        Map<String, Object> data = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> field : root.properties()) {
            JavaType type = requireType(field.getKey());
            data.put(field.getKey(), field.getValue().isNull() ? null : json.treeToValue(field.getValue(), type));
        }
        return stateOf(data);
    }

    private JavaType requireType(String key) {
        JavaType type = types.get(key);
        if (type == null) {
            throw new IllegalStateException("Graph state key '" + key + "' has no registered type");
        }
        return type;
    }
}
