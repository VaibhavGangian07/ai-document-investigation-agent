package com.northwind.investigator.embedding;

import com.northwind.investigator.config.InvestigatorProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Uses the real all-MiniLM-L6-v2 model (downloaded once into ./data/model-cache).
 */
class MiniLmEmbedderTest {

    static final String MODEL_URI = "https://media.githubusercontent.com/media/spring-projects/spring-ai/refs/heads/main/models/spring-ai-transformers/src/main/resources/onnx/all-MiniLM-L6-v2/model.onnx";

    private static MiniLmEmbedder embedder;

    @BeforeAll
    static void load() throws Exception {
        embedder = new MiniLmEmbedder(properties(256));
    }

    @AfterAll
    static void close() throws Exception {
        embedder.close();
    }

    static InvestigatorProperties properties(int maxInputTokens) {
        return new InvestigatorProperties(
                new InvestigatorProperties.Documents("classpath:seed-docs/*.md"),
                new InvestigatorProperties.Chunking(200, 10),
                new InvestigatorProperties.Embedding(MODEL_URI, "./data/model-cache", maxInputTokens),
                new InvestigatorProperties.Retrieval(20, 20, 60, 5, 0.2),
                new InvestigatorProperties.Llm("mock", Duration.ofSeconds(5), 1, 10),
                new InvestigatorProperties.Query(1000),
                new InvestigatorProperties.Clarification(3));
    }

    @Test
    void producesNormalized384DimensionalVectors() {
        float[] v = embedder.embed("Employees may carry forward unused annual leave.");
        assertThat(v).hasSize(384);
        assertThat(Vectors.cosine(v, v)).isCloseTo(1.0, within(1e-4));
    }

    @Test
    void paraphrasesAreCloserThanUnrelatedText() {
        float[] query = embedder.embed("time off after having a baby");
        float[] related = embedder.embed("The primary caregiver of a newborn is entitled to 16 weeks of paid parental leave.");
        float[] unrelated = embedder.embed("The travel desk will share itineraries one week before departure.");
        assertThat(Vectors.cosine(query, related)).isGreaterThan(Vectors.cosine(query, unrelated) + 0.1);
    }

    @Test
    void textBeyond128TokensStillAffectsTheEmbedding() {
        // ~150 tokens of identical prefix; only the tail differs (tokens 150+).
        String prefix = "policy ".repeat(150);
        float[] a = embedder.embed(prefix + "maternity leave is twenty six weeks for employees in india");
        float[] b = embedder.embed(prefix + "the offsite budget covers accommodation meals and activities");
        assertThat(Vectors.cosine(a, b)).isLessThan(0.9999);
    }

    @Test
    void controlWith128TokenLimitTheTailIsIgnored() throws Exception {
        // Proves the test above is meaningful: under the bundled 128-token limit the tails are cut off.
        MiniLmEmbedder truncating = new MiniLmEmbedder(properties(128));
        try {
            String prefix = "policy ".repeat(150);
            float[] a = truncating.embed(prefix + "maternity leave is twenty six weeks for employees in india");
            float[] b = truncating.embed(prefix + "the offsite budget covers accommodation meals and activities");
            assertThat(Vectors.cosine(a, b)).isGreaterThan(0.9999);
        } finally {
            truncating.close();
        }
    }
}
