package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.common.InvalidRequestException;
import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.investigation.InvestigationRequest;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InputValidatorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneOffset.UTC);

    private final InputValidator validator = new InputValidator(properties(100), CLOCK);

    private static InvestigatorProperties properties(int maxLength) {
        return new InvestigatorProperties(new InvestigatorProperties.Documents("classpath:x"),
                new InvestigatorProperties.Chunking(200, 10), new InvestigatorProperties.Embedding("file:x", "./x", 256),
                new InvestigatorProperties.Retrieval(20, 20, 60, 5, 0.2),
                new InvestigatorProperties.Llm("mock", Duration.ofSeconds(1), 1, 10),
                new InvestigatorProperties.Query(maxLength),
                new InvestigatorProperties.Clarification(3));
    }

    @Test
    void acceptsTrimmedQuestionAndDefaultsAsOfToToday() {
        var input = validator.validate(InvestigationRequest.question("  How much leave?  "));
        assertThat(input.question()).isEqualTo("How much leave?");
        assertThat(input.asOf()).isEqualTo(LocalDate.of(2026, 1, 15));
    }

    @Test
    void keepsAnExplicitAsOfDate() {
        var input = validator.validate(new InvestigationRequest("q", LocalDate.of(2025, 6, 1)));
        assertThat(input.asOf()).isEqualTo(LocalDate.of(2025, 6, 1));
    }

    @Test
    void rejectsEmptyOversizedAndControlCharacters() {
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.question(" ")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.question("x".repeat(101))))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("100");
        assertThatThrownBy(() -> validator.validate(InvestigationRequest.question("leave\u0000?")))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validate(new InvestigationRequest("q", LocalDate.of(1800, 1, 1))))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void clarificationIsTrimmedButOtherwiseVerbatim() {
        assertThat(validator.validateClarification("  I work in India, full-time. ")).isEqualTo("I work in India, full-time.");
    }

    @Test
    void rejectsEmptyOversizedAndControlCharacterClarifications() {
        assertThatThrownBy(() -> validator.validateClarification(null)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("clarification");
        assertThatThrownBy(() -> validator.validateClarification("  ")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validateClarification("x".repeat(101)))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> validator.validateClarification("India\u0007"))
                .isInstanceOf(InvalidRequestException.class);
    }
}
