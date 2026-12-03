package com.northwind.investigator.ingestion;

import com.northwind.investigator.ingestion.Chunker.ChunkSpan;
import com.northwind.investigator.ingestion.TextTokenizer.TokenSpan;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Chunker behaviour with a simple, predictable tokenizer: every word is one token,
 * and words longer than four letters are split into four-letter sub-word pieces
 * (mimicking word-piece tokenization).
 */
class TokenWindowChunkerTest {

    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9]+|[^\\sA-Za-z0-9]");

    private final TextTokenizer pieceTokenizer = text -> {
        List<TokenSpan> tokens = new ArrayList<>();
        Matcher m = WORD.matcher(text);
        while (m.find()) {
            for (int s = m.start(); s < m.end(); s += 4) {
                tokens.add(new TokenSpan(s, Math.min(s + 4, m.end())));
            }
        }
        return tokens;
    };

    private final TokenWindowChunker chunker = new TokenWindowChunker(pieceTokenizer);

    private static String words(int count) {
        return IntStream.range(0, count).mapToObj(i -> "w" + i).collect(Collectors.joining(" "));
    }

    @Test
    void emptyTextProducesNoChunks() {
        assertThat(chunker.chunk("", 10, 2)).isEmpty();
        assertThat(chunker.chunk("   \n ", 10, 2)).isEmpty();
    }

    @Test
    void shortTextIsOneChunk() {
        String text = "  short text here  ";
        List<ChunkSpan> chunks = chunker.chunk(text, 10, 2);
        assertThat(chunks).hasSize(1);
        assertThat(text.substring(chunks.get(0).start(), chunks.get(0).end())).isEqualTo("short text here");
    }

    @Test
    void zeroOverlapProducesAdjacentNonOverlappingChunks() {
        String text = words(25);
        List<ChunkSpan> chunks = chunker.chunk(text, 10, 0);
        assertThat(chunks).extracting(ChunkSpan::tokenCount).containsExactly(10, 10, 5);
        for (int i = 1; i < chunks.size(); i++) {
            assertThat(chunks.get(i).start()).isGreaterThan(chunks.get(i - 1).end());
            assertThat(text.substring(chunks.get(i - 1).end(), chunks.get(i).start())).isBlank();
        }
    }

    @Test
    void overlapSharesTokensBetweenConsecutiveChunks() {
        String text = words(30);
        List<ChunkSpan> chunks = chunker.chunk(text, 10, 3);
        for (int i = 1; i < chunks.size(); i++) {
            ChunkSpan prev = chunks.get(i - 1);
            ChunkSpan next = chunks.get(i);
            assertThat(next.start()).isLessThan(prev.end());
            String shared = text.substring(next.start(), prev.end());
            assertThat(shared.split(" ")).hasSize(3);
        }
    }

    @Test
    void chunksCoverWholeTextAndNeverExceedSize() {
        String text = words(57);
        List<ChunkSpan> chunks = chunker.chunk(text, 8, 2);
        assertThat(chunks.get(0).start()).isZero();
        assertThat(chunks.get(chunks.size() - 1).end()).isEqualTo(text.length());
        assertThat(chunks).allSatisfy(c -> assertThat(c.tokenCount()).isBetween(1, 8));
        for (int i = 1; i < chunks.size(); i++) {
            assertThat(chunks.get(i).start()).isGreaterThan(chunks.get(i - 1).start());
            assertThat(chunks.get(i).start()).isLessThanOrEqualTo(chunks.get(i - 1).end() + 1);
        }
    }

    @Test
    void wordsSplitIntoSubWordTokensAreNotCutAcrossChunks() {
        // "internationalization" = 5 sub-word tokens (positions 9-13); a hard cut at 12 tokens would split it.
        String text = "a b c d e f g h i internationalization j k l";
        List<ChunkSpan> chunks = chunker.chunk(text, 12, 0);
        assertThat(text.substring(chunks.get(0).start(), chunks.get(0).end())).isEqualTo("a b c d e f g h i");
        for (ChunkSpan c : chunks) {
            String chunkText = text.substring(c.start(), c.end());
            assertThat(chunkText).doesNotStartWith("nation").doesNotEndWith("inter");
        }
        assertThat(chunks).anySatisfy(c -> assertThat(text.substring(c.start(), c.end()))
                .contains("internationalization"));
    }

    @Test
    void invalidParametersAreRejected() {
        assertThatThrownBy(() -> chunker.chunk("a b", 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> chunker.chunk("a b", 5, 5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> chunker.chunk("a b", 5, -1)).isInstanceOf(IllegalArgumentException.class);
    }
}
