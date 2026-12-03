package com.northwind.investigator.embedding;

import com.northwind.investigator.config.InvestigatorProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.transformers.TransformersEmbeddingModel;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * all-MiniLM-L6-v2 embeddings computed in-process with ONNX Runtime via Spring AI.
 * <p>
 * The bundled tokenizer configuration truncates at 128 tokens; it is overridden here to
 * the configured limit (max 256, the model's real limit) so whole chunks are embedded.
 */
@Component
public class MiniLmEmbedder implements TextEmbedder {

    public static final String MODEL_ID = "all-MiniLM-L6-v2";
    static final int DIMENSIONS = 384;
    private static final String TOKENIZER = "classpath:/onnx/all-MiniLM-L6-v2/tokenizer.json";
    private static final Logger log = LoggerFactory.getLogger(MiniLmEmbedder.class);

    private final TransformersEmbeddingModel model;

    public MiniLmEmbedder(InvestigatorProperties properties) throws Exception {
        InvestigatorProperties.Embedding config = properties.embedding();
        String maxTokens = Integer.toString(config.maxInputTokens());
        model = new TransformersEmbeddingModel();
        model.setTokenizerResource(TOKENIZER);
        model.setTokenizerOptions(Map.of(
                "addSpecialTokens", "true",
                "truncation", "true",
                "padding", "true",
                "maxLength", maxTokens,
                "modelMaxLength", maxTokens));
        model.setModelResource(config.modelUri());
        model.setResourceCacheDirectory(config.cacheDirectory());
        log.info("Loading embedding model {} (first start downloads it to {})", MODEL_ID, config.cacheDirectory());
        model.afterPropertiesSet();
        int dims = model.embed("dimension check").length;
        if (dims != DIMENSIONS) {
            throw new IllegalStateException("Expected " + DIMENSIONS + "-dimensional embeddings, got " + dims);
        }
    }

    @Override
    public String modelId() {
        return MODEL_ID;
    }

    @Override
    public int dimensions() {
        return DIMENSIONS;
    }

    @Override
    public float[] embed(String text) {
        // One text per call: no padding interactions between inputs of different lengths.
        return Vectors.normalize(model.embed(text));
    }

    @PreDestroy
    void close() throws Exception {
        model.close();
    }
}
