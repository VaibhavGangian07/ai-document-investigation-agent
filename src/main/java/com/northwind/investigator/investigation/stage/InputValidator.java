package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.common.InvalidRequestException;
import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.investigation.InvestigationRequest;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;

/**
 * Stage ②: input validation, outside the graph. Rejects empty, oversized or malformed input
 * with HTTP 400. Text is only trimmed, never rewritten.
 */
@Component
public class InputValidator {

    private static final LocalDate EARLIEST = LocalDate.of(1900, 1, 1);
    private static final LocalDate LATEST = LocalDate.of(2100, 12, 31);

    private final int maxLength;
    private final Clock clock;

    public InputValidator(InvestigatorProperties properties, Clock clock) {
        this.maxLength = properties.query().maxLength();
        this.clock = clock;
    }

    public record ValidatedQuestion(String question, LocalDate asOf) {
    }

    public ValidatedQuestion validate(InvestigationRequest request) {
        if (request == null) {
            throw new InvalidRequestException("Request body is required.");
        }
        LocalDate asOf = request.asOf() == null ? LocalDate.now(clock) : request.asOf();
        if (asOf.isBefore(EARLIEST) || asOf.isAfter(LATEST)) {
            throw new InvalidRequestException("asOf must be between " + EARLIEST + " and " + LATEST + ".");
        }
        return new ValidatedQuestion(text("question", request.question()), asOf);
    }

    /** Validates a clarification for a paused investigation; returns it trimmed. */
    public String validateClarification(String clarification) {
        return text("clarification", clarification);
    }

    private String text(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new InvalidRequestException(field + " must not be empty.");
        }
        String trimmed = value.strip();
        if (trimmed.length() > maxLength) {
            throw new InvalidRequestException(field + " must be at most " + maxLength + " characters.");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') {
                throw new InvalidRequestException(field + " contains control characters.");
            }
        }
        return trimmed;
    }
}
