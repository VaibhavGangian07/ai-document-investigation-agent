package com.northwind.investigator.investigation;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.investigation.graph.InvestigationGraph;
import com.northwind.investigator.investigation.graph.InvestigationState;
import com.northwind.investigator.investigation.graph.RunContext;
import com.northwind.investigator.investigation.stage.InputValidator;
import com.northwind.investigator.investigation.trace.InvestigationTrace;
import com.northwind.investigator.investigation.trace.Stage;
import com.northwind.investigator.investigation.trace.TraceStatus;
import com.northwind.investigator.llm.LlmException;
import com.northwind.investigator.security.AccessScope;
import com.northwind.investigator.security.audit.SecurityAuditService;
import com.northwind.investigator.security.audit.SecurityEventType;
import io.micrometer.core.instrument.MeterRegistry;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphResume;
import org.bsc.langgraph4j.RunnableConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Starts and resumes investigations. Everything around the graph happens here: input validation,
 * ownership checks on resume, persisting outcomes, refusals and failures, and deleting the graph's
 * checkpoints once a terminal result and its audit trail are saved.
 * <p>
 * Any failure stops the investigation (fail closed): it is saved with an ERROR state and its
 * partial trace, and never turned into an outcome.
 */
@Service
public class InvestigationService {

    private static final Logger log = LoggerFactory.getLogger(InvestigationService.class);

    static final String START_METHOD = "POST";
    static final String START_PATH = "/api/investigations";
    static final String RESUME_PATH = "/api/investigations/{id}/clarifications";

    private final InputValidator inputValidator;
    private final InvestigationGraph graph;
    private final InvestigationRepository investigations;
    private final InvestigationRecorder recorder;
    private final SecurityAuditService securityAudit;
    private final MeterRegistry meters;
    private final ObjectMapper json;
    private final Clock clock;
    private final int maxRounds;

    public InvestigationService(InputValidator inputValidator, InvestigationGraph graph,
                                InvestigationRepository investigations, InvestigationRecorder recorder,
                                SecurityAuditService securityAudit, MeterRegistry meters, ObjectMapper json,
                                Clock clock, InvestigatorProperties properties) {
        this.inputValidator = inputValidator;
        this.graph = graph;
        this.investigations = investigations;
        this.recorder = recorder;
        this.securityAudit = securityAudit;
        this.meters = meters;
        this.json = json;
        this.clock = clock;
        this.maxRounds = properties.clarification().maxRounds();
    }

    /**
     * @throws com.northwind.investigator.common.InvalidRequestException invalid input (400); nothing is saved
     * @throws UnsafeRequestException                                     refused as unsafe (422); saved as REFUSED
     * @throws InvestigationFailedException                               a stage failed; saved as ERROR if possible
     */
    public InvestigationReport start(InvestigationRequest request, AccessScope caller) {
        long started = clock.millis();
        InputValidator.ValidatedQuestion input = inputValidator.validate(request);

        Investigation investigation = new Investigation(UUID.randomUUID().toString(), caller.username(),
                caller.role(), input.question(), input.asOf(), clock.instant());
        recorder.start(investigation);
        String id = investigation.getId();
        InvestigationTrace trace = new InvestigationTrace(id, 0, recorder, json, clock);
        RunContext run = new RunContext(caller, trace);
        return run(id, trace, START_PATH, () -> {
            trace.begin(Stage.INPUT_VALIDATION, started);
            trace.end(TraceStatus.PASSED, "Question accepted", details("questionLength", input.question().length(),
                    "asOf", input.asOf(), "role", caller.role(), "readableClassifications", caller.classifications(),
                    "next", InvestigationGraph.SAFETY_SCREEN));
            Map<String, Object> initial = new LinkedHashMap<>();
            initial.put(InvestigationState.INVESTIGATION_ID, id);
            initial.put(InvestigationState.QUESTION, input.question());
            initial.put(InvestigationState.AS_OF, input.asOf());
            RunnableConfig config = run.config(id);
            return graph.compiled().invoke(initial, config).orElse(null);
        }, run);
    }

    /**
     * Resumes an investigation that is waiting for clarification, for its owner only.
     *
     * @throws InvestigationNotFoundException unknown id (404)
     * @throws AccessDeniedException          the caller does not own the investigation (403)
     * @throws com.northwind.investigator.common.InvalidRequestException invalid clarification (400)
     * @throws InvestigationConflictException not awaiting clarification, or the limit was reached (409)
     * @throws UnsafeRequestException         unsafe clarification: the whole investigation is refused (422)
     * @throws InvestigationFailedException   a stage failed
     */
    public InvestigationReport resume(String investigationId, String clarification, AccessScope caller) {
        long started = clock.millis();
        Investigation investigation = investigations.findById(investigationId)
                .orElseThrow(() -> new InvestigationNotFoundException(investigationId));
        if (!investigation.getUsername().equals(caller.username())) {
            throw new AccessDeniedException("Investigation " + investigationId + " belongs to another user");
        }
        String text = inputValidator.validateClarification(clarification);
        if (!investigation.isResumable()) {
            throw new InvestigationConflictException(notResumableReason(investigation));
        }
        String investigatedText = investigation.getInvestigatedText() + " " + text;
        if (!recorder.claimForResume(investigationId, investigatedText)) {
            throw new InvestigationConflictException("This investigation is no longer awaiting clarification.");
        }

        InvestigationTrace trace;
        try {
            trace = new InvestigationTrace(investigationId, recorder.lastSequence(investigationId), recorder, json, clock);
        } catch (RuntimeException e) {
            // Claimed but not started: record the failure so the investigation is not left IN_PROGRESS.
            throw failedBeforeRun(investigationId, e);
        }
        RunContext run = new RunContext(caller, trace);
        int round = investigation.getClarificationRounds() + 1;
        return run(investigationId, trace, RESUME_PATH, () -> {
            trace.begin(Stage.CLARIFICATION_RECEIVED, started);
            trace.end(TraceStatus.PASSED, "Clarification " + round + " of " + maxRounds + " received; resuming",
                    details("clarification", text, "round", round, "maxRounds", maxRounds,
                            "investigatedText", investigatedText, "role", caller.role(),
                            "next", InvestigationGraph.APPLY_CLARIFICATION));
            CompiledGraph<InvestigationState> compiled = graph.compiled();
            RunnableConfig config = run.config(investigationId);
            // The clarification is appended verbatim to the checkpointed state, then the run continues.
            RunnableConfig updated = compiled.updateState(config,
                    Map.of(InvestigationState.CLARIFICATIONS, List.of(text)));
            // updateState keeps the run's metadata, so the resumed run uses this caller's context.
            return compiled.invoke(new GraphResume(), updated).orElse(null);
        }, run);
    }

    private interface GraphRun {
        InvestigationState execute() throws Exception;
    }

    private InvestigationReport run(String id, InvestigationTrace trace, String path, GraphRun graphRun, RunContext run) {
        InvestigationState state;
        try {
            state = graphRun.execute();
            if (state == null) {
                // Interrupted runs return no final state; read the paused state from the checkpoint.
                state = graph.compiled().getState(run.config(id)).state();
            }
        } catch (Exception e) {
            throw failed(trace, e);
        }

        try {
            if (state.refusal().isPresent()) {
                InvestigationState.Refusal refusal = state.refusal().get();
                recorder.refuse(id);
                securityAudit.record(SecurityEventType.UNSAFE_REQUEST_REFUSED, run.caller().username(), START_METHOD,
                        path.replace("{id}", id), refusal.reasonCode() + " (investigation " + id + ")");
                deleteCheckpoints(id);
                count(ProcessingState.REFUSED, null);
                throw new UnsafeRequestException(id, refusal.reasonCode(), refusal.reason());
            }
            InvestigationReport report = state.report()
                    .orElseThrow(() -> new IllegalStateException("The graph ended without a report"));
            recorder.finish(id, report.outcome(), json.writeValueAsString(report), report.resumable());
            if (!report.resumable()) {
                // Terminal: the result and the full trace are saved, so execution state can go.
                deleteCheckpoints(id);
            }
            count(ProcessingState.FINISHED, report.outcome());
            log.info("Investigation {} {}: {}", id, report.resumable() ? "paused" : "finished", report.outcome());
            return report;
        } catch (UnsafeRequestException e) {
            throw e;
        } catch (RuntimeException e) {
            throw failed(trace, e);
        }
    }

    private InvestigationFailedException failed(InvestigationTrace trace, Exception failure) {
        FailureCode code = FailureCode.of(failure);
        Stage stage = trace.current();
        String id = trace.investigationId();
        log.error("Investigation {} failed at {} with {}", id, stage, code, failure);
        boolean recorded = false;
        try {
            if (stage != null) {
                trace.end(TraceStatus.FAILED, "Stage failed: " + code, failureDetail(code, failure));
            }
            recorder.fail(id, stage, code);
            recorded = true;
            deleteCheckpoints(id);
        } catch (RuntimeException e) {
            log.error("Could not record the failure of investigation {}", id, e);
            failure.addSuppressed(e);
        }
        count(ProcessingState.ERROR, null);
        return new InvestigationFailedException(id, stage, code, recorded, failure);
    }

    private InvestigationFailedException failedBeforeRun(String id, RuntimeException failure) {
        FailureCode code = FailureCode.of(failure);
        log.error("Investigation {} failed before resuming with {}", id, code, failure);
        boolean recorded = false;
        try {
            recorder.fail(id, null, code);
            recorded = true;
            deleteCheckpoints(id);
        } catch (RuntimeException e) {
            log.error("Could not record the failure of investigation {}", id, e);
            failure.addSuppressed(e);
        }
        count(ProcessingState.ERROR, null);
        return new InvestigationFailedException(id, null, code, recorded, failure);
    }

    private void deleteCheckpoints(String id) {
        int deleted = graph.saver().deleteThread(id);
        log.debug("Deleted {} checkpoint(s) of investigation {}", deleted, id);
    }

    private String notResumableReason(Investigation investigation) {
        if (investigation.getOutcome() == InvestigationOutcome.CLARIFICATION_REQUIRED
                && investigation.getState() == ProcessingState.FINISHED) {
            return "The clarification limit was reached. Start a new investigation with a more specific question.";
        }
        if (investigation.getState() == ProcessingState.IN_PROGRESS) {
            return "This investigation is already being processed.";
        }
        return "This investigation is not awaiting clarification.";
    }

    private void count(ProcessingState state, InvestigationOutcome outcome) {
        meters.counter("investigator.investigations", "state", state.name(),
                "outcome", outcome == null ? "none" : outcome.name()).increment();
    }

    /** Failure details for the trace; internal exception messages are only kept for AI failures. */
    private static Map<String, Object> failureDetail(FailureCode code, Exception failure) {
        if (FailureCode.rootOf(failure) instanceof LlmException llm) {
            return details("code", code, "operation", llm.operation(), "kind", llm.kind(),
                    "attempts", llm.attempts(), "message", llm.getMessage());
        }
        return details("code", code, "exception", FailureCode.rootOf(failure).getClass().getSimpleName());
    }

    private static Map<String, Object> details(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
