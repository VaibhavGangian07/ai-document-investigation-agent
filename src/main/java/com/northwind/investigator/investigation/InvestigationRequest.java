package com.northwind.investigator.investigation;

import java.time.LocalDate;

/**
 * A request to investigate. Either a new {@code question}, or a follow-up to an investigation
 * that ended with {@link InvestigationOutcome#CLARIFICATION_REQUIRED}: {@code followUpTo} plus
 * the user's {@code clarification}.
 *
 * @param asOf the date the answer should apply to; defaults to today
 */
public record InvestigationRequest(String question, String followUpTo, String clarification, LocalDate asOf) {

    public static InvestigationRequest question(String question) {
        return new InvestigationRequest(question, null, null, null);
    }

    public static InvestigationRequest followUp(String followUpTo, String clarification) {
        return new InvestigationRequest(null, followUpTo, clarification, null);
    }
}
