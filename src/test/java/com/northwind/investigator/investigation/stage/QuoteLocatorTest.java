package com.northwind.investigator.investigation.stage;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QuoteLocatorTest {

    private static final String TEXT = "## Leave\n\nEmployees may carry forward up to\n15 days of unused leave. Fees are INR 1,000.";

    @Test
    void findsQuoteAcrossLineBreaksWithExactOffsets() {
        var span = QuoteLocator.find(TEXT, "carry forward up to 15 days").orElseThrow();
        assertThat(TEXT.substring(span.start(), span.end())).isEqualTo("carry forward up to\n15 days");
    }

    @Test
    void rejectsChangedWordsCaseAndPunctuation() {
        assertThat(QuoteLocator.find(TEXT, "carry forward up to 20 days")).isEmpty();
        assertThat(QuoteLocator.find(TEXT, "Carry forward up to 15 days")).isEmpty();
        assertThat(QuoteLocator.find(TEXT, "")).isEmpty();
        assertThat(QuoteLocator.find(TEXT, null)).isEmpty();
    }

    @Test
    void regexCharactersInQuotesAreLiteral() {
        assertThat(QuoteLocator.find("Cost (approx.) is $5.", "(approx.) is $5.")).isPresent();
    }

    @Test
    void valuesMustBeStatedInTheQuote() {
        assertThat(QuoteLocator.valueInQuote("15 days", "up to 15 days")).isTrue();
        assertThat(QuoteLocator.valueInQuote("INR 1000", "INR 1,000 per month")).isTrue();
        assertThat(QuoteLocator.valueInQuote("20 days", "up to 15 days")).isFalse();
        assertThat(QuoteLocator.valueInQuote("monthly", "paid Monthly")).isTrue();
        assertThat(QuoteLocator.valueInQuote("weekly", "paid monthly")).isFalse();
        assertThat(QuoteLocator.valueInQuote(null, "anything")).isTrue();
    }

    @Test
    void reportsNumbersMissingFromSource() {
        assertThat(QuoteLocator.numbersMissingFrom("15 days, or 20 in 2025", "15 days in 2025")).containsExactly("20");
    }
}
