package com.northwind.investigator.common;

import com.northwind.investigator.document.DocumentNotFoundException;
import com.northwind.investigator.investigation.FailureCode;
import com.northwind.investigator.investigation.InvestigationConflictException;
import com.northwind.investigator.investigation.InvestigationFailedException;
import com.northwind.investigator.investigation.InvestigationNotFoundException;
import com.northwind.investigator.investigation.UnsafeRequestException;
import com.northwind.investigator.security.AuditingAccessDeniedHandler;
import com.northwind.investigator.security.AuditingAuthenticationEntryPoint;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import java.io.IOException;
import java.net.URI;
import java.util.UUID;

/**
 * Maps every failure to an RFC 9457 problem response with a stable {@code code}:
 * <table>
 *   <tr><td>400</td><td>INVALID_INPUT</td><td>malformed or invalid request</td></tr>
 *   <tr><td>401</td><td>AUTHENTICATION_REQUIRED</td><td>missing or wrong credentials (security filter chain)</td></tr>
 *   <tr><td>403</td><td>ACCESS_DENIED</td><td>not allowed; audited as a security event</td></tr>
 *   <tr><td>404</td><td>NOT_FOUND</td><td>unknown document or investigation</td></tr>
 *   <tr><td>409</td><td>INVESTIGATION_NOT_RESUMABLE</td><td>not awaiting clarification, or the limit was reached</td></tr>
 *   <tr><td>422</td><td>REFUSED_UNSAFE</td><td>refused by safety screening; audited</td></tr>
 *   <tr><td>503</td><td>AI_UNAVAILABLE, AI_INVALID_RESPONSE, RETRIEVAL_UNAVAILABLE, PERSISTENCE_UNAVAILABLE</td>
 *       <td>a dependency failed; the investigation stopped (fail closed)</td></tr>
 *   <tr><td>500</td><td>INTERNAL_ERROR</td><td>unexpected; carries a reference id for the logs</td></tr>
 * </table>
 * Failures are never turned into investigation outcomes, and internal details (exception messages,
 * stack traces) are never returned. Investigation failures carry the investigation id, so the saved
 * partial audit trail can be inspected.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final AuditingAccessDeniedHandler accessDenied;
    private final AuditingAuthenticationEntryPoint authenticationRequired;

    public ApiExceptionHandler(AuditingAccessDeniedHandler accessDenied,
                               AuditingAuthenticationEntryPoint authenticationRequired) {
        this.accessDenied = accessDenied;
        this.authenticationRequired = authenticationRequired;
    }

    // 400 ------------------------------------------------------------------------------------------

    @ExceptionHandler({ConstraintViolationException.class, HandlerMethodValidationException.class,
            MethodArgumentNotValidException.class, HttpMessageNotReadableException.class, TypeMismatchException.class})
    ProblemDetail invalidInput(Exception e, HttpServletRequest request) {
        return problem(request, HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Request is invalid.");
    }

    @ExceptionHandler(InvalidRequestException.class)
    ProblemDetail invalidRequest(InvalidRequestException e, HttpServletRequest request) {
        return problem(request, HttpStatus.BAD_REQUEST, "INVALID_INPUT", e.getMessage());
    }

    // 401 / 403: written by the security handlers, so they are audited the same way as filter-level denials.

    @ExceptionHandler(AccessDeniedException.class)
    void accessDenied(AccessDeniedException e, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        accessDenied.handle(request, response, e);
    }

    @ExceptionHandler(AuthenticationException.class)
    void authenticationRequired(AuthenticationException e, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        authenticationRequired.commence(request, response, e);
    }

    // 404 / 409 / 422 ------------------------------------------------------------------------------

    @ExceptionHandler({DocumentNotFoundException.class, InvestigationNotFoundException.class})
    ProblemDetail notFound(RuntimeException e, HttpServletRequest request) {
        return problem(request, HttpStatus.NOT_FOUND, "NOT_FOUND", e.getMessage());
    }

    @ExceptionHandler(InvestigationConflictException.class)
    ProblemDetail conflict(InvestigationConflictException e, HttpServletRequest request) {
        return problem(request, HttpStatus.CONFLICT, "INVESTIGATION_NOT_RESUMABLE", e.getMessage());
    }

    @ExceptionHandler(UnsafeRequestException.class)
    ProblemDetail unsafe(UnsafeRequestException e, HttpServletRequest request) {
        ProblemDetail problem = problem(request, HttpStatus.UNPROCESSABLE_CONTENT, "REFUSED_UNSAFE",
                "The request was refused: " + e.getMessage());
        problem.setProperty("reasonCode", e.reasonCode());
        problem.setProperty("investigationId", e.investigationId());
        return problem;
    }

    // 503 / 500 ------------------------------------------------------------------------------------

    @ExceptionHandler(InvestigationFailedException.class)
    ProblemDetail investigationFailed(InvestigationFailedException e, HttpServletRequest request) {
        FailureCode code = e.code();
        ProblemDetail problem = code == FailureCode.INTERNAL_ERROR
                ? internal(request, e.investigationId())
                : problem(request, HttpStatus.SERVICE_UNAVAILABLE, code.name(), unavailable(code)
                + (e.recorded() ? " The investigation was stopped and saved with its partial audit trail."
                : " The investigation was stopped."));
        problem.setProperty("investigationId", e.investigationId());
        problem.setProperty("failedStage", e.stage() == null ? null : e.stage().name());
        return problem;
    }

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail persistence(DataAccessException e, HttpServletRequest request) {
        log.error("Database failure on {} {}", request.getMethod(), request.getRequestURI(), e);
        return problem(request, HttpStatus.SERVICE_UNAVAILABLE, FailureCode.PERSISTENCE_UNAVAILABLE.name(),
                unavailable(FailureCode.PERSISTENCE_UNAVAILABLE));
    }

    /** Anything else. Spring MVC's own errors (unknown path, wrong method or media type) keep their status. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception e, HttpServletRequest request) {
        if (e instanceof ErrorResponse framework) {
            HttpStatusCode status = framework.getStatusCode();
            HttpStatus known = HttpStatus.resolve(status.value());
            String code = status.value() == 400 ? "INVALID_INPUT"
                    : known == null ? "HTTP_" + status.value() : known.name();
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(status,
                    known == null ? "Request failed." : known.getReasonPhrase() + ".");
            problem.setInstance(URI.create(request.getRequestURI()));
            problem.setProperty("code", code);
            return ResponseEntity.status(status).body(problem);
        }
        String reference = UUID.randomUUID().toString();
        log.error("Unexpected failure {} on {} {}", reference, request.getMethod(), request.getRequestURI(), e);
        return ResponseEntity.internalServerError().body(internal(request, reference));
    }

    private static ProblemDetail internal(HttpServletRequest request, String reference) {
        ProblemDetail problem = problem(request, HttpStatus.INTERNAL_SERVER_ERROR, FailureCode.INTERNAL_ERROR.name(),
                "An unexpected error occurred. Quote the reference id when reporting it.");
        problem.setProperty("referenceId", reference);
        return problem;
    }

    private static String unavailable(FailureCode code) {
        return switch (code) {
            case AI_UNAVAILABLE -> "The AI service is unavailable or did not respond in time.";
            case AI_INVALID_RESPONSE -> "The AI service returned an invalid response.";
            case RETRIEVAL_UNAVAILABLE -> "Document search is unavailable.";
            case PERSISTENCE_UNAVAILABLE -> "The database is unavailable.";
            case INTERNAL_ERROR -> "An unexpected error occurred.";
        };
    }

    static ProblemDetail problem(HttpServletRequest request, HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setInstance(URI.create(request.getRequestURI()));
        problem.setProperty("code", code);
        return problem;
    }
}
