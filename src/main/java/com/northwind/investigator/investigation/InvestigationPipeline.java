package com.northwind.investigator.investigation;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.investigation.stage.ComparisonVerifier;
import com.northwind.investigator.investigation.stage.ContentSafetyScreen;
import com.northwind.investigator.investigation.stage.EvidenceGrounding;
import com.northwind.investigator.investigation.stage.GroundedEvidence;
import com.northwind.investigator.investigation.stage.InputValidator;
import com.northwind.investigator.investigation.stage.InputValidator.ValidatedInput;
import com.northwind.investigator.investigation.stage.ItemState;
import com.northwind.investigator.investigation.stage.RequestSafetyScreen;
import com.northwind.investigator.investigation.stage.ScreenedPassage;
import com.northwind.investigator.investigation.stage.SufficiencyAssessor;
import com.northwind.investigator.investigation.trace.InvestigationTrace;
import com.northwind.investigator.investigation.trace.Stage;
import com.northwind.investigator.investigation.trace.TraceStatus;
import com.northwind.investigator.llm.LlmCallResult;
import com.northwind.investigator.llm.LlmException;
import com.northwind.investigator.llm.LlmGateway;
import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.llm.contract.Extraction;
import com.northwind.investigator.llm.contract.Understanding;
import com.northwind.investigator.llm.contract.Understanding.RequiredInformation;
import com.northwind.investigator.retrieval.RetrievalResult;
import com.northwind.investigator.retrieval.RetrievalResult.RetrievedChunk;
import com.northwind.investigator.retrieval.Retriever;
import com.northwind.investigator.security.AccessScope;
import com.northwind.investigator.security.audit.SecurityAuditService;
import com.northwind.investigator.security.audit.SecurityEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Runs an investigation through stages ② to ⑩ and records every stage in the audit trace.
 * <p>
 * The model only analyses; Java verifies every model output against the retrieved passages and
 * decides the outcome. Any failure stops the investigation (fail closed): it is saved with an
 * ERROR state and its partial trace, and never turned into an outcome.
 */
@Service
public class InvestigationPipeline {

    private static final Logger log = LoggerFactory.getLogger(InvestigationPipeline.class);

    /** Where investigations are requested; used for security events raised by the pipeline. */
    static final String ENDPOINT_METHOD = "POST";
    static final String ENDPOINT_PATH = "/api/investigations";

    private final InputValidator inputValidator;
    private final RequestSafetyScreen requestSafety;
    private final ContentSafetyScreen contentSafety;
    private final EvidenceGrounding grounding;
    private final ComparisonVerifier comparisonVerifier;
    private final SufficiencyAssessor sufficiency;
    private final LlmGateway llm;
    private final Retriever retriever;
    private final InvestigationRecorder recorder;
    private final SecurityAuditService securityAudit;
    private final ObjectMapper json;
    private final Clock clock;
    private final int topK;

    public InvestigationPipeline(InputValidator inputValidator, RequestSafetyScreen requestSafety,
                                 ContentSafetyScreen contentSafety, EvidenceGrounding grounding,
                                 ComparisonVerifier comparisonVerifier, SufficiencyAssessor sufficiency,
                                 LlmGateway llm, Retriever retriever, InvestigationRecorder recorder,
                                 SecurityAuditService securityAudit, ObjectMapper json, Clock clock,
                                 InvestigatorProperties properties) {
        this.inputValidator = inputValidator;
        this.requestSafety = requestSafety;
        this.contentSafety = contentSafety;
        this.grounding = grounding;
        this.comparisonVerifier = comparisonVerifier;
        this.sufficiency = sufficiency;
        this.llm = llm;
        this.retriever = retriever;
        this.recorder = recorder;
        this.securityAudit = securityAudit;
        this.json = json;
        this.clock = clock;
        this.topK = properties.retrieval().topK();
    }

    /**
     * @throws com.northwind.investigator.common.InvalidRequestException invalid input (400); nothing is saved
     * @throws org.springframework.security.access.AccessDeniedException follow-up to another user's investigation (403)
     * @throws UnsafeRequestException                                     refused as unsafe (422); saved as REFUSED
     * @throws InvestigationFailedException                               a stage failed; saved as ERROR if possible
     */
    public InvestigationReport investigate(InvestigationRequest request, AccessScope caller) {
        long started = clock.millis();
        ValidatedInput input = inputValidator.validate(request, caller);

        Investigation investigation = new Investigation(UUID.randomUUID().toString(), caller.username(),
                caller.role(), input.question(), input.clarification(), input.followUpTo(),
                input.investigatedText(), input.asOf(), clock.instant());
        recorder.start(investigation);
        InvestigationTrace trace = new InvestigationTrace(investigation.getId(), recorder, json, clock);
        try {
            trace.begin(Stage.INPUT_VALIDATION, started);
            trace.end(TraceStatus.PASSED, input.followUpTo() == null ? "Question accepted"
                            : "Follow-up accepted; investigating the original question plus the clarification",
                    details("questionLength", input.question().length(), "followUpTo", input.followUpTo(),
                            "investigatedText", input.investigatedText(), "asOf", input.asOf(),
                            "role", caller.role(), "readableClassifications", caller.classifications()));
            return run(investigation, input, caller, trace);
        } catch (UnsafeRequestException e) {
            throw e;
        } catch (RuntimeException e) {
            throw failed(trace, e);
        }
    }

    private InvestigationReport run(Investigation investigation, ValidatedInput input, AccessScope caller,
                                    InvestigationTrace trace) {
        ReportAssembler report = new ReportAssembler(investigation);
        String text = input.investigatedText();

        // ③ Safety screening of the request.
        trace.begin(Stage.SAFETY_SCREENING);
        var refusal = requestSafety.screen(text);
        if (refusal.isPresent()) {
            throw refuse(trace, caller, refusal.get().reasonCode(), refusal.get().reason(), "pattern");
        }
        trace.end(TraceStatus.PASSED, "No unsafe request pattern found", details("screened", "request text"));

        // ④ Query understanding: analysis only, the text is never rewritten.
        trace.begin(Stage.QUERY_UNDERSTANDING);
        LlmCallResult<Understanding.Result> understood = llm.understand(new Understanding.Request(text));
        Understanding.Result u = understood.value();
        Map<String, Object> understanding = details("intent", u.intent(), "requiredInformation", u.requiredInformation(),
                "constraints", u.constraints(), "ambiguous", u.ambiguous(),
                "clarificationQuestions", u.clarificationQuestions(), "unsafe", u.unsafe(), "llm", llmCall(understood));
        if (u.unsafe()) {
            throw refuse(trace, caller, "MODEL_FLAGGED_UNSAFE",
                    u.unsafeReason() == null ? "The request was judged unsafe." : u.unsafeReason(), "model");
        }
        if (u.ambiguous()) {
            trace.end(TraceStatus.STOPPED, "Question is ambiguous; clarification required", understanding);
            return finish(investigation, report.unassessed(u.requiredInformation())
                    .clarification(u.clarificationQuestions()));
        }
        trace.end(TraceStatus.PASSED, u.requiredInformation().size() + " required information item(s) identified",
                understanding);
        List<RequiredInformation> required = u.requiredInformation();
        report.unassessed(required);

        // ⑤ Retrieval with the unrewritten text; access filter applied inside the retriever.
        trace.begin(Stage.RETRIEVAL);
        RetrievalResult retrieved;
        try {
            retrieved = retriever.retrieve(text, caller, topK);
        } catch (RuntimeException e) {
            throw new RetrievalUnavailableException("Retrieval failed", e);
        }
        Map<String, Object> retrieval = details("query", retrieved.query(), "topK", retrieved.topK(),
                "accessibleChunks", retrieved.accessibleChunks(), "vectorCandidates", retrieved.vectorCandidates(),
                "keywordCandidates", retrieved.keywordCandidates(), "latencyMs", retrieved.latencyMillis(),
                "chunks", retrieved.chunks().stream().map(c -> details("rank", c.rank(), "chunkId", c.chunkId(),
                        "documentId", c.documentId(), "fusedScore", c.fusedScore(), "vectorRank", c.vectorRank(),
                        "vectorScore", c.vectorScore(), "keywordRank", c.keywordRank(),
                        "keywordScore", c.keywordScore())).toList());
        if (retrieved.isEmpty()) {
            trace.end(TraceStatus.STOPPED, "No relevant passage found", retrieval);
            return finish(investigation, report.insufficient(descriptions(required)));
        }
        trace.end(TraceStatus.PASSED, retrieved.chunks().size() + " passage(s) retrieved", retrieval);

        // ⑥ Content safety screening of the passages.
        trace.begin(Stage.CONTENT_SCREENING);
        ContentSafetyScreen.Screened screened = contentSafety.screen(retrieved.chunks());
        report.excluded(screened.excluded());
        Map<String, Object> screening = details("kept", screened.kept().stream().map(ScreenedPassage::chunkId).toList(),
                "excluded", screened.excluded());
        if (screened.kept().isEmpty()) {
            trace.end(TraceStatus.STOPPED, "Every retrieved passage was excluded", screening);
            return finish(investigation, report.insufficient(descriptions(required)));
        }
        trace.end(TraceStatus.PASSED, screened.excluded().isEmpty() ? "No instruction-like content found"
                : screened.excluded().size() + " instruction-like paragraph(s) excluded", screening);

        // ⑦ Evidence extraction (model) and deterministic grounding (Java).
        trace.begin(Stage.EVIDENCE_EXTRACTION);
        LlmCallResult<Extraction.Result> extracted = llm.extract(new Extraction.Request(text, required,
                screened.kept().stream().map(p -> new Extraction.Passage(p.chunkId(), p.chunk().documentId(),
                        p.chunk().documentTitle(), p.text())).toList()));
        trace.end(TraceStatus.PASSED, extracted.value().facts().size() + " fact(s) proposed",
                details("facts", extracted.value().facts(), "llm", llmCall(extracted)));

        trace.begin(Stage.EVIDENCE_GROUNDING);
        Set<String> excludedIds = screened.excluded().stream().filter(ContentSafetyScreen.Exclusion::wholePassage)
                .map(ContentSafetyScreen.Exclusion::chunkId).collect(Collectors.toSet());
        EvidenceGrounding.Result grounded = grounding.ground(extracted.value().facts(), required, screened.kept(),
                excludedIds, caller);
        List<GroundedEvidence> evidence = grounded.accepted();
        trace.end(TraceStatus.PASSED, evidence.size() + " fact(s) verified, " + grounded.rejected().size() + " rejected",
                details("accepted", evidence.stream().map(InvestigationPipeline::describe).toList(),
                        "rejected", grounded.rejected().stream().map(r -> details("reason", r.reason(),
                                "detail", r.detail(), "requiredItemId", r.fact().requiredItemId(),
                                "chunkId", r.fact().chunkId(), "quote", r.fact().quote(),
                                "value", r.fact().value())).toList()));

        // ⑧ Evidence comparison (model, metadata-assisted) and verification (Java).
        trace.begin(Stage.EVIDENCE_COMPARISON);
        Comparison.Result comparison = null;
        if (evidence.isEmpty()) {
            trace.end(TraceStatus.PASSED, "No verified evidence; comparison skipped", details());
        } else {
            LlmCallResult<Comparison.Result> compared = llm.compare(new Comparison.Request(text, u.constraints(),
                    input.asOf(), required, evidence.stream().map(GroundedEvidence::toComparisonEvidence).toList()));
            comparison = compared.value();
            trace.end(TraceStatus.PASSED, comparison.items().size() + " item assessment(s) returned",
                    details("assessments", comparison.items(), "asOf", input.asOf(), "llm", llmCall(compared)));
        }

        trace.begin(Stage.COMPARISON_VERIFICATION);
        List<ItemState> states = comparisonVerifier.verify(required, evidence, comparison, input.asOf());
        report.assessed(states, evidence);
        long adjusted = states.stream().filter(s -> !s.adjustments().isEmpty()).count();
        trace.end(TraceStatus.PASSED, adjusted == 0 ? "Assessments verified without changes"
                : adjusted + " item assessment(s) corrected", details("items", states));

        // ⑨ Sufficiency.
        trace.begin(Stage.SUFFICIENCY);
        SufficiencyAssessor.Decision decision = sufficiency.assess(states, evidence);
        Map<String, Object> sufficiencyDetail = details("outcome", decision.outcome(), "reasons", decision.reasons(),
                "gaps", decision.gaps(), "clarificationQuestions", decision.clarificationQuestions());
        if (!decision.sufficient()) {
            trace.end(TraceStatus.STOPPED, String.join("; ", decision.reasons()), sufficiencyDetail);
            return finish(investigation, decision.outcome() == InvestigationOutcome.CLARIFICATION_REQUIRED
                    ? report.clarification(decision.clarificationQuestions())
                    : report.insufficient(decision.gaps()));
        }
        trace.end(TraceStatus.PASSED, "Evidence is sufficient to answer", sufficiencyDetail);

        // ⑩ Answer composition as individual cited claims.
        trace.begin(Stage.ANSWER_COMPOSITION);
        Set<String> relevant = states.stream().flatMap(s -> java.util.stream.Stream.concat(
                s.supportingEvidenceIds().stream(), s.conflicts().stream().flatMap(c -> c.evidenceIds().stream())))
                .collect(Collectors.toSet());
        LlmCallResult<Composition.Result> composed = llm.compose(new Composition.Request(text, required,
                states.stream().map(s -> new Comparison.ItemAssessment(s.requiredItemId(), s.status(),
                        s.supportingEvidenceIds(), s.conflicts(), s.condition())).toList(),
                evidence.stream().filter(e -> relevant.contains(e.evidenceId()))
                        .map(GroundedEvidence::toComparisonEvidence).toList()));
        Composition.Result answer = composed.value();
        trace.end(TraceStatus.PASSED, answer.claims().size() + " claim(s) composed",
                details("claims", answer.claims(), "conflictNotes", answer.conflictNotes(), "gaps", answer.gaps(),
                        "nextAction", answer.nextAction(), "llm", llmCall(composed)));

        // Final validation and decision (⑪, ⑫) follow in the next milestone.
        Map<String, RetrievedChunk> passages = screened.kept().stream().map(ScreenedPassage::chunk)
                .collect(Collectors.toMap(RetrievedChunk::chunkId, Function.identity(), (a, b) -> a));
        return finish(investigation, report.completed(ReportAssembler.claims(answer.claims(), passages),
                answer.nextAction()));
    }

    private InvestigationReport finish(Investigation investigation, InvestigationReport report) {
        recorder.finish(investigation.getId(), report.outcome(), json.writeValueAsString(report));
        log.info("Investigation {} finished: {}", investigation.getId(), report.outcome());
        return report;
    }

    private UnsafeRequestException refuse(InvestigationTrace trace, AccessScope caller, String reasonCode,
                                          String reason, String source) {
        trace.end(TraceStatus.REFUSED, reason, details("reasonCode", reasonCode, "detectedBy", source));
        recorder.refuse(trace.investigationId());
        securityAudit.record(SecurityEventType.UNSAFE_REQUEST_REFUSED, caller.username(), ENDPOINT_METHOD,
                ENDPOINT_PATH, reasonCode + " (investigation " + trace.investigationId() + ")");
        return new UnsafeRequestException(trace.investigationId(), reasonCode, reason);
    }

    private InvestigationFailedException failed(InvestigationTrace trace, RuntimeException failure) {
        FailureCode code = FailureCode.of(failure);
        Stage stage = trace.current();
        log.error("Investigation {} failed at {} with {}", trace.investigationId(), stage, code, failure);
        boolean recorded = false;
        try {
            if (stage != null) {
                trace.end(TraceStatus.FAILED, "Stage failed: " + code, failureDetail(code, failure));
            }
            recorder.fail(trace.investigationId(), stage, code);
            recorded = true;
        } catch (RuntimeException e) {
            log.error("Could not record the failure of investigation {}", trace.investigationId(), e);
            failure.addSuppressed(e);
        }
        return new InvestigationFailedException(trace.investigationId(), stage, code, recorded, failure);
    }

    /** Failure details for the trace; internal exception messages are only kept for AI failures. */
    private static Map<String, Object> failureDetail(FailureCode code, RuntimeException failure) {
        if (failure instanceof LlmException llm) {
            return details("code", code, "operation", llm.operation(), "kind", llm.kind(),
                    "attempts", llm.attempts(), "message", llm.getMessage());
        }
        return details("code", code, "exception", failure.getClass().getSimpleName());
    }

    private static Map<String, Object> describe(GroundedEvidence e) {
        return details("evidenceId", e.evidenceId(), "requiredItemId", e.requiredItemId(), "chunkId", e.chunkId(),
                "documentId", e.documentId(), "section", e.section(), "quote", e.quote(),
                "quoteStart", e.quoteStart(), "quoteEnd", e.quoteEnd(), "value", e.value(), "claim", e.claim());
    }

    private static Map<String, Object> llmCall(LlmCallResult<?> call) {
        return details("provider", call.provider(), "attempts", call.attempts(), "durationMs", call.durationMs());
    }

    private static List<String> descriptions(List<RequiredInformation> required) {
        return required.stream().map(RequiredInformation::description).toList();
    }

    /** An ordered map that, unlike {@code Map.of}, accepts null values. */
    static Map<String, Object> details(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }
}
