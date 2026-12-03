package com.northwind.investigator.investigation;

import com.northwind.investigator.investigation.InvestigationQueryService.InvestigationSummary;
import com.northwind.investigator.investigation.InvestigationQueryService.InvestigationView;
import com.northwind.investigator.investigation.InvestigationQueryService.TraceEntryView;
import com.northwind.investigator.security.CurrentCaller;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;

/**
 * The investigation API. Every endpoint acts as the authenticated caller; an investigation can
 * only be read or resumed by the user who started it.
 * <ul>
 *   <li>{@code POST /api/investigations} starts one (201, Location header). A report that asks for
 *       clarification has {@code resumable=true}.</li>
 *   <li>{@code POST /api/investigations/{id}/clarifications} answers the clarification question and
 *       continues the same investigation (200).</li>
 *   <li>{@code GET /api/investigations}, {@code GET /api/investigations/{id}} and
 *       {@code GET /api/investigations/{id}/trace} read the caller's investigations and audit trails.</li>
 * </ul>
 * Errors are RFC 9457 problem responses (see {@link com.northwind.investigator.common.ApiExceptionHandler}).
 */
@Validated
@RestController
@RequestMapping("/api/investigations")
public class InvestigationController {

    private final InvestigationService service;
    private final InvestigationQueryService queries;
    private final CurrentCaller caller;

    public InvestigationController(InvestigationService service, InvestigationQueryService queries,
                                   CurrentCaller caller) {
        this.service = service;
        this.queries = queries;
        this.caller = caller;
    }

    /** The user's reply to a clarification question, used verbatim. */
    public record ClarificationRequest(String clarification) {
    }

    @PostMapping
    public ResponseEntity<InvestigationReport> start(@RequestBody InvestigationRequest request,
                                                     UriComponentsBuilder uri) {
        InvestigationReport report = service.start(request, caller.accessScope());
        return ResponseEntity.created(uri.path("/api/investigations/{id}").build(report.investigationId()))
                .body(report);
    }

    @PostMapping("/{id}/clarifications")
    public InvestigationReport clarify(@PathVariable String id, @RequestBody ClarificationRequest request) {
        return service.resume(id, request.clarification(), caller.accessScope());
    }

    @GetMapping
    public List<InvestigationSummary> list(@RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return queries.list(caller.accessScope(), limit);
    }

    @GetMapping("/{id}")
    public InvestigationView get(@PathVariable String id) {
        return queries.get(id, caller.accessScope());
    }

    @GetMapping("/{id}/trace")
    public List<TraceEntryView> trace(@PathVariable String id) {
        return queries.trace(id, caller.accessScope());
    }
}
