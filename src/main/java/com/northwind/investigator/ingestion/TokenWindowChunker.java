package com.northwind.investigator.ingestion;

import com.northwind.investigator.ingestion.TextTokenizer.TokenSpan;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Fixed-size sliding-window chunker measured in tokens.
 * <ul>
 *   <li>Each chunk holds at most {@code sizeTokens} tokens.</li>
 *   <li>Consecutive chunks share roughly {@code overlapTokens} tokens.</li>
 *   <li>Boundaries are moved to whitespace where possible so words are not split
 *       (a word split into sub-word tokens stays in one chunk).</li>
 * </ul>
 * Chunks are character spans of the original text, so offsets stay exact.
 */
@Component
public class TokenWindowChunker implements Chunker {

    private final TextTokenizer tokenizer;

    public TokenWindowChunker(TextTokenizer tokenizer) {
        this.tokenizer = tokenizer;
    }

    @Override
    public List<ChunkSpan> chunk(String text, int sizeTokens, int overlapTokens) {
        if (sizeTokens < 1) {
            throw new IllegalArgumentException("sizeTokens must be positive");
        }
        if (overlapTokens < 0 || overlapTokens >= sizeTokens) {
            throw new IllegalArgumentException("overlapTokens must be in [0, sizeTokens)");
        }
        List<TokenSpan> tokens = tokenizer.tokenize(text);
        int n = tokens.size();
        List<ChunkSpan> chunks = new ArrayList<>();
        if (n == 0) {
            return chunks;
        }
        // Never back off more than a quarter of the window when looking for a word boundary.
        int maxBackoff = Math.max(1, sizeTokens / 4);

        int start = 0;
        while (start < n) {
            int end = Math.min(start + sizeTokens, n);
            if (end < n) {
                int candidate = end;
                while (candidate > start + 1 && end - candidate < maxBackoff && !startsWord(tokens, candidate)) {
                    candidate--;
                }
                if (startsWord(tokens, candidate)) {
                    end = candidate;
                }
            }
            chunks.add(new ChunkSpan(tokens.get(start).start(), tokens.get(end - 1).end(), end - start));
            if (end == n) {
                break;
            }
            int next = Math.max(end - overlapTokens, start + 1);
            while (next < end && !startsWord(tokens, next)) {
                next++;
            }
            start = next;
        }
        return chunks;
    }

    /** True if token {@code i} begins a new word, i.e. whitespace separates it from the previous token. */
    private static boolean startsWord(List<TokenSpan> tokens, int i) {
        return i == 0 || i >= tokens.size() || tokens.get(i).start() > tokens.get(i - 1).end();
    }
}
