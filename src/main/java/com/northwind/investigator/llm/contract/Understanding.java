package com.northwind.investigator.llm.contract;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * Stage: query understanding. The model analyses the question; it never rewrites it.
 */
public final class Understanding {

    private Understanding() {
    }

    public record Request(String question) {
    }

    /**
     * @param intent                 what the user wants to find out
     * @param requiredInformation    the information items needed to answer
     * @param constraints            conditions stated by the user (time point, scope, ...), verbatim
     * @param ambiguous              true if the question cannot be investigated as asked
     * @param clarificationQuestions specific questions to ask the user when ambiguous
     * @param unsafe                 true if the request asks the agent to do something other than investigate
     * @param unsafeReason           short reason when unsafe
     */
    public record Result(
            @NotBlank String intent,
            @NotNull List<@Valid @NotNull RequiredInformation> requiredInformation,
            @NotNull List<@NotBlank String> constraints,
            boolean ambiguous,
            @NotNull List<@NotBlank String> clarificationQuestions,
            boolean unsafe,
            String unsafeReason) {

        @JsonIgnore
        @AssertTrue(message = "an ambiguous result must include clarification questions")
        public boolean isClarificationConsistent() {
            return !ambiguous || (clarificationQuestions != null && !clarificationQuestions.isEmpty());
        }

        @JsonIgnore
        @AssertTrue(message = "a clear, safe result must include at least one required information item")
        public boolean isRequiredInformationConsistent() {
            return ambiguous || unsafe || (requiredInformation != null && !requiredInformation.isEmpty());
        }
    }

    /**
     * @param id          short identifier, e.g. {@code R1}
     * @param description the information needed, in the user's terms
     */
    public record RequiredInformation(@NotBlank String id, @NotBlank String description) {
    }
}
