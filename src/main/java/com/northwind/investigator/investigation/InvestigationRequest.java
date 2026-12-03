package com.northwind.investigator.investigation;

import java.time.LocalDate;

/**
 * A request to investigate a question.
 *
 * @param asOf the date the answer should apply to; defaults to today
 */
public record InvestigationRequest(String question, LocalDate asOf) {

    public static InvestigationRequest question(String question) {
        return new InvestigationRequest(question, null);
    }
}
