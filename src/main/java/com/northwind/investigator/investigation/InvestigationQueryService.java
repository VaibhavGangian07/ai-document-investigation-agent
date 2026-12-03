package com.northwind.investigator.investigation;

import com.northwind.investigator.investigation.trace.Stage;
import com.northwind.investigator.investigation.trace.TraceEntry;
import com.northwind.investigator.investigation.trace.TraceEntryRepository;
import com.northwind.investigator.investigation.trace.TraceStatus;
import com.northwind.investigator.security.AccessScope;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Read access to investigations and their audit trails. An investigation is visible to the user
 * who started it only; anyone else gets 403 (recorded as a security event).
 */
@Service
public class InvestigationQueryService {

    private final InvestigationRepository investigations;
    private final TraceEntryRepository traces;
    private final ObjectMapper json;

    public InvestigationQueryService(InvestigationRepository investigations, TraceEntryRepository traces,
                                     ObjectMapper json) {
        this.investigations = investigations;
        this.traces = traces;
        this.json = json;
    }

    /**
     * @param report the latest report; present when {@code status} is FINISHED (including while paused)
     */
    public record InvestigationView(String investigationId, ProcessingState status, InvestigationOutcome outcome,
                                    boolean resumable, int clarificationRounds, String question, LocalDate asOf,
                                    Instant createdAt, Instant finishedAt, Stage failedStage, FailureCode failureCode,
                                    InvestigationReport report) {
    }

    public record InvestigationSummary(String investigationId, ProcessingState status, InvestigationOutcome outcome,
                                       boolean resumable, String question, Instant createdAt, Instant finishedAt) {
    }

    /**
     * One audit trail entry.
     *
     * @param step   the step in the architecture (e.g. ⑦, ⑪a, HITL)
     * @param node   the graph node that recorded it, or {@code service}
     * @param detail structured inputs, outputs and decisions of the step
     */
    public record TraceEntryView(int sequence, String step, Stage stage, String node, TraceStatus status,
                                 String summary, JsonNode detail, long durationMs, Instant recordedAt) {
    }

    public List<InvestigationSummary> list(AccessScope caller, int limit) {
        return investigations.findByUsernameOrderByCreatedAtDesc(caller.username(), PageRequest.of(0, limit))
                .stream()
                .map(i -> new InvestigationSummary(i.getId(), i.getState(), i.getOutcome(), i.isResumable(),
                        i.getQuestion(), i.getCreatedAt(), i.getFinishedAt()))
                .toList();
    }

    public InvestigationView get(String id, AccessScope caller) {
        Investigation i = owned(id, caller);
        // While a resumed round runs, the stored report belongs to the previous round: not shown.
        InvestigationReport report = i.getState() == ProcessingState.FINISHED && i.getReport() != null
                ? json.readValue(i.getReport(), InvestigationReport.class) : null;
        return new InvestigationView(i.getId(), i.getState(), i.getOutcome(), i.isResumable(),
                i.getClarificationRounds(), i.getQuestion(), i.getAsOf(), i.getCreatedAt(), i.getFinishedAt(),
                i.getFailedStage(), i.getFailureCode(), report);
    }

    public List<TraceEntryView> trace(String id, AccessScope caller) {
        owned(id, caller);
        return traces.findByInvestigationIdOrderBySequence(id).stream()
                .map(t -> new TraceEntryView(t.getSequence(), t.getStage().step(), t.getStage(), t.getNode(),
                        t.getStatus(), t.getSummary(), t.getDetail() == null ? null : json.readTree(t.getDetail()),
                        t.getDurationMs(), t.getRecordedAt()))
                .toList();
    }

    private Investigation owned(String id, AccessScope caller) {
        Investigation investigation = investigations.findById(id)
                .orElseThrow(() -> new InvestigationNotFoundException(id));
        if (!investigation.getUsername().equals(caller.username())) {
            throw new AccessDeniedException("Investigation " + id + " belongs to another user");
        }
        return investigation;
    }
}
