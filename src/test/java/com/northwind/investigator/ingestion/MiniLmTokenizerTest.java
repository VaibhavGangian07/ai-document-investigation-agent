package com.northwind.investigator.ingestion;

import com.northwind.investigator.ingestion.TextTokenizer.TokenSpan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MiniLmTokenizerTest {

    private static MiniLmTokenizer tokenizer;

    @BeforeAll
    static void load() {
        tokenizer = new MiniLmTokenizer();
    }

    @AfterAll
    static void close() {
        tokenizer.close();
    }

    @Test
    void spansMapBackToOriginalText() {
        String text = "Employees may carry forward up to 15 days.";
        List<TokenSpan> tokens = tokenizer.tokenize(text);
        assertThat(tokens).isNotEmpty();
        assertThat(text.substring(tokens.get(0).start(), tokens.get(0).end())).isEqualToIgnoringCase("Employees");
        assertThat(tokens.get(tokens.size() - 1).end()).isEqualTo(text.length());
        for (int i = 1; i < tokens.size(); i++) {
            assertThat(tokens.get(i).start()).isGreaterThanOrEqualTo(tokens.get(i - 1).end());
        }
    }

    @Test
    void longTextIsNotTruncatedAt128Tokens() {
        String text = "leave ".repeat(400).trim();
        assertThat(tokenizer.tokenize(text)).hasSize(400);
    }

    @Test
    void rareWordsAreSplitIntoContiguousSubWordTokens() {
        String text = "encashed";
        List<TokenSpan> tokens = tokenizer.tokenize(text);
        assertThat(tokens.size()).isGreaterThan(1);
        for (int i = 1; i < tokens.size(); i++) {
            assertThat(tokens.get(i).start()).isEqualTo(tokens.get(i - 1).end());
        }
    }

    @Test
    void emptyTextHasNoTokens() {
        assertThat(tokenizer.tokenize("")).isEmpty();
    }
}
