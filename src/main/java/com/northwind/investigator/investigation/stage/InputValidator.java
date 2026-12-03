package com.northwind.investigator.investigation.stage;

import com.northwind.investigator.common.InvalidRequestException;
import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.investigation.Investigation;
import com.northwind.investigator.investigation.InvestigationOutcome;
import com.northwind.investigator.investigation.InvestigationRepository;
import com.northwind.investigator.investigation.InvestigationRequest;
import com.northwind.investigator.investigation.ProcessingState;
import com.northwind.investigator.security.AccessScope;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Stage ②: input validation. Rejects empty, oversized or malformed input and bad
 * follow-up links with HTTP 400; a link to another user's investigation is a 403.
 * <p>
 * The question is only trimmed, never rewritten. A follow-up investigates the text of the
 * investigation it follows plus the clarification, concatenated verbatim.
 */
@Component
public class InputValidator {

    private static final LocalDate EARLIEST = LocalDate.of(1900, 1, 1);
    private static final LocalDate LATEST = LocalDate.of(2100, 12, 31);

    private final InvestigationRepository investigations;
    private final int maxLength;
    private final Clock clock;

    public InputValidator(InvestigationRepository investigations, InvestigatorProperties properties, Clock clock) {
        this.investigations = investigations;
        this.maxLength = properties.query().maxLength();
        this.clock = clock;
    }

    /**
     * @param question         the original question (for a follow-up, the followed investigation's text)
     * @param clarification    the user's clarification, for a follow-up
     * @param investigatedText the text used for understanding and retrieval
     */
    public record ValidatedInput(String question, String clarification, String followUpTo,
                                 String investigatedText, LocalDate asOf) {
    }

    public ValidatedInput validate(InvestigationRequest request, AccessScope caller) {
        if (request == null) {
            throw new InvalidRequestException("Request body is required.");
        }
        LocalDate asOf = request.asOf() == null ? LocalDate.now(clock) : request.asOf();
        if (asOf.isBefore(EARLIEST) || asOf.isAfter(LATEST)) {
            throw new InvalidRequestException("asOf must be between " + EARLIEST + " and " + LATEST + ".");
        }

        if (request.followUpTo() == null) {
            if (!isBlank(request.clarification())) {
                throw new InvalidRequestException("A clarification is only accepted together with followUpTo.");
            }
            String question = text("question", request.question());
            return new ValidatedInput(question, null, null, question, asOf);
        }

        if (!isBlank(request.question())) {
            throw new InvalidRequestException("A follow-up takes a clarification, not a new question.");
        }
        String clarification = text("clarification", request.clarification());
        Investigation parent = followedInvestigation(request.followUpTo(), caller);
        String investigated = parent.getInvestigatedText() + " " + clarification;
        if (investigated.length() > 2 * maxLength) {
            throw new InvalidRequestException("The question and its clarifications are too long; ask a new question.");
        }
        return new ValidatedInput(parent.getInvestigatedText(), clarification, parent.getId(), investigated, asOf);
    }

    private Investigation followedInvestigation(String id, AccessScope caller) {
        try {
            UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new InvalidRequestException("followUpTo is not a valid investigation id.");
        }
        Investigation parent = investigations.findById(id)
                .orElseThrow(() -> new InvalidRequestException("followUpTo refers to an unknown investigation."));
        if (!parent.getUsername().equals(caller.username())) {
            throw new AccessDeniedException("Investigation " + id + " belongs to another user");
        }
        if (parent.getState() != ProcessingState.FINISHED
                || parent.getOutcome() != InvestigationOutcome.CLARIFICATION_REQUIRED) {
            throw new InvalidRequestException("Only an investigation that asked for clarification can be followed up.");
        }
        return parent;
    }

    private String text(String field, String value) {
        if (isBlank(value)) {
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

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
