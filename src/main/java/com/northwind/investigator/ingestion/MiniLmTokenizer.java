package com.northwind.investigator.ingestion;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.djl.huggingface.tokenizers.jni.CharSpan;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Tokenizer of the all-MiniLM-L6-v2 embedding model, so chunk sizes are measured in
 * the same tokens the embedding model sees.
 * <p>
 * The bundled tokenizer.json is configured to truncate/pad to 128 tokens; both are
 * disabled here so the full text is tokenized and spans map back to the original text.
 */
@Component
public class MiniLmTokenizer implements TextTokenizer {

    static final String TOKENIZER_RESOURCE = "/onnx/all-MiniLM-L6-v2/tokenizer.json";

    private final HuggingFaceTokenizer tokenizer;

    public MiniLmTokenizer() {
        try (InputStream in = MiniLmTokenizer.class.getResourceAsStream(TOKENIZER_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("MiniLM tokenizer not found on classpath: " + TOKENIZER_RESOURCE);
            }
            this.tokenizer = HuggingFaceTokenizer.newInstance(in, Map.of(
                    "addSpecialTokens", "false",
                    "truncation", "false",
                    "padding", "false"));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to load MiniLM tokenizer", e);
        }
    }

    @Override
    public List<TokenSpan> tokenize(String text) {
        if (text.isEmpty()) {
            return List.of();
        }
        Encoding encoding = tokenizer.encode(text);
        CharSpan[] spans = encoding.getCharTokenSpans();
        List<TokenSpan> result = new ArrayList<>(spans.length);
        for (CharSpan span : spans) {
            // Special tokens are disabled; skip any span without a character mapping defensively.
            if (span != null && span.getEnd() > span.getStart()) {
                result.add(new TokenSpan(span.getStart(), span.getEnd()));
            }
        }
        return result;
    }

    @PreDestroy
    void close() {
        tokenizer.close();
    }
}
