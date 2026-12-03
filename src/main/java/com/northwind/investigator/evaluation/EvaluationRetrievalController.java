package com.northwind.investigator.evaluation;

import com.northwind.investigator.common.InvalidRequestException;
import com.northwind.investigator.retrieval.RetrievalResult;
import com.northwind.investigator.retrieval.Retriever;
import com.northwind.investigator.security.AccessScope;
import com.northwind.investigator.security.CurrentCaller;
import com.northwind.investigator.security.Role;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Retrieval-only endpoint for the Python evaluation scripts. Exists only under the
 * {@code evaluation} profile and is HR-only (security configuration).
 * <p>
 * {@code asRole} lets an HR evaluator run a query with a <em>lower</em> access scope
 * (EMPLOYEE), to verify that restricted chunks are never returned. It can never raise
 * the scope above the caller's own.
 */
@Profile("evaluation")
@RestController
@RequestMapping("/api/eval")
public class EvaluationRetrievalController {

    private final Retriever retriever;
    private final CurrentCaller caller;

    public EvaluationRetrievalController(Retriever retriever, CurrentCaller caller) {
        this.retriever = retriever;
        this.caller = caller;
    }

    @PostMapping("/retrieve")
    public RetrievalResult retrieve(@Valid @RequestBody RetrievalRequest request) {
        AccessScope own = caller.accessScope();
        AccessScope scope = own;
        if (request.asRole() != null && request.asRole() != own.role()) {
            if (!own.classifications().containsAll(request.asRole().readableClassifications())) {
                throw new InvalidRequestException("asRole cannot exceed the caller's own access scope");
            }
            scope = AccessScope.of(own.username(), request.asRole());
        }
        return retriever.retrieve(request.query(), scope, request.topK() == null ? 10 : request.topK());
    }

    public record RetrievalRequest(
            @NotBlank @Size(max = 1000) String query,
            @Min(1) @Max(50) Integer topK,
            Role asRole) {
    }
}
