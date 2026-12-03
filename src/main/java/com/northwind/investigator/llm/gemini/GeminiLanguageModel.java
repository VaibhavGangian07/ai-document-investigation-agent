package com.northwind.investigator.llm.gemini;

import com.northwind.investigator.llm.LanguageModel;
import com.northwind.investigator.llm.LlmException;
import com.northwind.investigator.llm.LlmException.Kind;
import com.northwind.investigator.llm.LlmOperation;
import com.northwind.investigator.llm.contract.ClaimValidation;
import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.llm.contract.Extraction;
import com.northwind.investigator.llm.contract.Understanding;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link LanguageModel} backed by the Gemini API ({@code generateContent}).
 * <p>
 * Every operation is one request with a task-specific instruction, the operation's input as JSON
 * inside a {@code <data>} block, temperature 0, and a JSON schema generated from the operation's
 * result record, so the model must answer in exactly that structure. The model's output is only a
 * proposal: {@link com.northwind.investigator.llm.LlmGateway} validates its structure and the
 * investigation stages verify every quote, reference and decision in Java.
 * <p>
 * Rate limiting, timeouts and retries are applied by the gateway, not here. Failures are reported
 * as {@link LlmException} without the response body or credentials.
 */
public class GeminiLanguageModel implements LanguageModel {

    public static final String NAME = "gemini";

    private final GeminiProperties properties;
    private final ObjectMapper json;
    private final RestClient client;
    private final Map<Class<?>, Map<String, Object>> schemas = new ConcurrentHashMap<>();

    public GeminiLanguageModel(GeminiProperties properties, ObjectMapper json, Duration timeout) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new IllegalStateException("investigator.llm.provider=gemini needs GEMINI_API_KEY to be set");
        }
        this.properties = properties;
        this.json = json;
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        requests.setReadTimeout(timeout);
        this.client = RestClient.builder()
                .baseUrl(properties.baseUrl().toString())
                .requestFactory(requests)
                // The key is sent as a header, never in the URL, so it cannot end up in access logs.
                .defaultHeader("x-goog-api-key", properties.apiKey())
                .build();
    }

    @Override
    public String name() {
        return NAME + ":" + properties.model();
    }

    @Override
    public Understanding.Result understand(Understanding.Request request) {
        return generate(LlmOperation.QUERY_UNDERSTANDING, GeminiPrompts.UNDERSTANDING, request, Understanding.Result.class);
    }

    @Override
    public Extraction.Result extract(Extraction.Request request) {
        return generate(LlmOperation.EVIDENCE_EXTRACTION, GeminiPrompts.EXTRACTION, request, Extraction.Result.class);
    }

    @Override
    public Comparison.Result compare(Comparison.Request request) {
        return generate(LlmOperation.EVIDENCE_COMPARISON, GeminiPrompts.COMPARISON, request, Comparison.Result.class);
    }

    @Override
    public Composition.Result compose(Composition.Request request) {
        return generate(LlmOperation.ANSWER_COMPOSITION, GeminiPrompts.COMPOSITION, request, Composition.Result.class);
    }

    @Override
    public ClaimValidation.Result validateClaims(ClaimValidation.Request request) {
        return generate(LlmOperation.SEMANTIC_VALIDATION, GeminiPrompts.CLAIM_VALIDATION, request,
                ClaimValidation.Result.class);
    }

    <T> T generate(LlmOperation operation, String task, Object input, Class<T> resultType) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", GeminiPrompts.SYSTEM))));
        body.put("contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text",
                task + "\n\n<data>\n" + json.writeValueAsString(input) + "\n</data>")))));
        body.put("generationConfig", Map.of(
                "temperature", 0,
                "responseMimeType", "application/json",
                "responseJsonSchema", schema(resultType)));

        JsonNode response;
        try {
            response = client.post()
                    .uri("/models/{model}:generateContent", properties.model())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw new LlmException(Kind.UNAVAILABLE, operation, 1, "Gemini returned HTTP " + e.getStatusCode().value(), null);
        } catch (RestClientException e) {
            throw new LlmException(Kind.UNAVAILABLE, operation, 1, "Gemini request failed: "
                    + e.getClass().getSimpleName(), null);
        }
        return parse(operation, response, resultType);
    }

    private <T> T parse(LlmOperation operation, JsonNode response, Class<T> resultType) {
        if (response == null) {
            throw invalid(operation, "empty response");
        }
        JsonNode candidate = response.path("candidates").path(0);
        if (candidate.isMissingNode()) {
            String reason = response.path("promptFeedback").path("blockReason").asString("no candidates");
            throw invalid(operation, "no answer (" + reason + ")");
        }
        String finish = candidate.path("finishReason").asString("");
        if (!finish.isEmpty() && !finish.equals("STOP")) {
            throw invalid(operation, "generation stopped: " + finish);
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode part : candidate.path("content").path("parts")) {
            if (!part.path("thought").asBoolean(false) && part.has("text")) {
                text.append(part.path("text").asString());
            }
        }
        if (text.isEmpty()) {
            throw invalid(operation, "answer has no text");
        }
        try {
            return json.readValue(text.toString(), resultType);
        } catch (JacksonException e) {
            throw invalid(operation, "answer is not valid " + resultType.getSimpleName() + " JSON");
        }
    }

    /** The JSON schema of a result record, as Gemini's {@code responseJsonSchema}. */
    private Map<String, Object> schema(Class<?> type) {
        return schemas.computeIfAbsent(type, t -> {
            Map<String, Object> schema = new LinkedHashMap<>(new BeanOutputConverter<>(t).getJsonSchemaMap());
            schema.remove("$schema");
            return schema;
        });
    }

    private static LlmException invalid(LlmOperation operation, String message) {
        return new LlmException(Kind.INVALID_RESPONSE, operation, 1, "Gemini " + message, null);
    }
}
