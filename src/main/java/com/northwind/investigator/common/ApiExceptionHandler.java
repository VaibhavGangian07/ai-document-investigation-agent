package com.northwind.investigator.common;

import com.northwind.investigator.document.DocumentNotFoundException;
import jakarta.validation.ConstraintViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

/**
 * Maps application exceptions to RFC 9457 problem responses.
 * <p>
 * Security exceptions (401/403) are deliberately not handled here: they propagate to
 * the security filter chain, which audits them. The full error model, including
 * AI and persistence failures, is completed in a later milestone.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(DocumentNotFoundException.class)
    ProblemDetail notFound(DocumentNotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler({ConstraintViolationException.class, HandlerMethodValidationException.class})
    ProblemDetail invalidInput(Exception e) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Request parameters are invalid.");
    }

    static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return problem;
    }
}
