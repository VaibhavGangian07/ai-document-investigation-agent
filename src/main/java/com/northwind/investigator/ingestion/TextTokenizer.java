package com.northwind.investigator.ingestion;

import java.util.List;

/**
 * Splits text into tokens and reports each token's character span in the input.
 * Implementations must not truncate, pad or add special tokens.
 */
public interface TextTokenizer {

    List<TokenSpan> tokenize(String text);

    /**
     * Character span of one token: {@code text.substring(start, end)}.
     */
    record TokenSpan(int start, int end) {
    }
}
