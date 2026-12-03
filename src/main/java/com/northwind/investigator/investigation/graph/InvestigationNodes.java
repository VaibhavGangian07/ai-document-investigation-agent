package com.northwind.investigator.investigation.graph;

import com.northwind.investigator.config.InvestigatorProperties;
import com.northwind.investigator.investigation.InvestigationOutcome;
import com.northwind.investigator.investigation.InvestigationReport;
import com.northwind.investigator.investigation.ReportAssembler;
import com.northwind.investigator.investigation.RetrievalUnavailableException;
import com.northwind.investigator.investigation.graph.InvestigationState.PendingClarification;
import com.northwind.investigator.investigation.graph.InvestigationState.Refusal;
import com.northwind.investigator.investigation.InvestigationReport.AnswerClaim;
import com.northwind.investigator.investigation.InvestigationReport.RejectedClaim;
import com.northwind.investigator.investigation.stage.ClaimValidator;
import com.northwind.investigator.investigation.stage.ClaimValidator.ValidCitation;
import com.northwind.investigator.investigation.stage.ClaimValidator.ValidatedClaim;
import com.northwind.investigator.investigation.stage.ComparisonVerifier;
import com.northwind.investigator.investigation.stage.ContentSafetyScreen;
import com.northwind.investigator.investigation.stage.EvidenceGrounding;
import com.northwind.investigator.investigation.stage.FinalDecision;
import com.northwind.investigator.investigation.stage.GroundedEvidence;
import com.northwind.investigator.investigation.stage.ItemState;
import com.northwind.investigator.investigation.stage.RequestSafetyScreen;
import com.northwind.investigator.investigation.stage.ScreenedPassage;
import com.northwind.investigator.investigation.stage.SufficiencyAssessor;
import com.northwind.investigator.investigation.stage.VerdictVerifier;
import com.northwind.investigator.investigation.stage.VerdictVerifier.FinalVerdict;
import com.northwind.investigator.investigation.trace.InvestigationTrace;
import com.northwind.investigator.investigation.trace.Stage;
import com.northwind.investigator.investigation.trace.TraceStatus;
import com.northwind.investigator.llm.LlmCallResult;
import com.northwind.investigator.llm.LlmGateway;
import com.northwind.investigator.llm.contract.ClaimValidation;
import com.northwind.investigator.llm.contract.Comparison;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.llm.contract.Extraction;
import com.northwind.investigator.llm.contract.Understanding;
import com.northwind.investigator.llm.contract.Understanding.RequiredInformation;
import com.northwind.investigator.retrieval.RetrievalResult;
import com.northwind.investigator.retrieval.Retriever;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.state.AgentState;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.northwind.investigator.investigation.graph.InvestigationState.*;

/**
 * The investigation graph's nodes. Each node reuses the stage services of the investigation
 * package, records one or more audit trace entries, and returns a partial state update. Nodes
 * that branch store their decision in {@link InvestigationState#ROUTE}; the graph's conditional
 * edges only read it, so every routing decision is made, and justified in the trace, in Java.
 */
@Component
public class InvestigationNodes {

    /** Routes chosen by branching nodes. */
    public static final String CONTINUE = "continue";
    public static final String CLARIFY = "clarify";
    public static final String CLARIFICATION_LIMIT = "clarification_limit";
    public static final String DECIDE = "decide";
    public static final String REFUSED = "refused";

    private final RequestSafetyScreen requestSafety;
    private final ContentSafetyScreen contentSafety;
    private final EvidenceGrounding grounding;
    private final ComparisonVerifier comparisonVerifier;
    private final SufficiencyAssessor sufficiency;
    private final ClaimValidator claimValidator;
    private final VerdictVerifier verdictVerifier;
    private final FinalDecision finalDecision;
    private final LlmGateway llm;
    private final Retriever retriever;
    private final int topK;
    private final int maxRounds;

    public InvestigationNodes(RequestSafetyScreen requestSafety, ContentSafetyScreen contentSafety,
                              EvidenceGrounding grounding, ComparisonVerifier comparisonVerifier,
                              SufficiencyAssessor sufficiency, ClaimValidator claimValidator,
                              VerdictVerifier verdictVerifier, FinalDecision finalDecision, LlmGateway llm,
                              Retriever retriever, InvestigatorProperties properties) {
        this.requestSafety = requestSafety;
        this.contentSafety = contentSafety;
        this.grounding = grounding;
        this.comparisonVerifier = comparisonVerifier;
        this.sufficiency = sufficiency;
        this.claimValidator = claimValidator;
        this.verdictVerifier = verdictVerifier;
        this.finalDecision = finalDecision;
        this.llm = llm;
        this.retriever = retriever;
        this.topK = properties.retrieval().topK();
        this.maxRounds = properties.clarification().maxRounds();
    }

    // ③ ------------------------------------------------------------------------------------------

    Map<String, Object> safetyScreen(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.SAFETY_SCREENING);
        String text = state.investigatedText();
        var refusal = requestSafety.screen(text);
        if (refusal.isPresent()) {
            return refuse(trace, refusal.get().reasonCode(), refusal.get().reason(), "pattern");
        }
        trace.end(TraceStatus.PASSED, "No unsafe request pattern found",
                details("screenedText", text, "round", state.clarifications().size(), "next", "understand_query"));
        return Map.of(ROUTE, CONTINUE);
    }

    // ④ ------------------------------------------------------------------------------------------

    Map<String, Object> understandQuery(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.QUERY_UNDERSTANDING);
        LlmCallResult<Understanding.Result> call = llm.understand(new Understanding.Request(state.investigatedText()));
        Understanding.Result u = call.value();
        Map<String, Object> detail = details("intent", u.intent(), "requiredInformation", u.requiredInformation(),
                "constraints", u.constraints(), "ambiguous", u.ambiguous(),
                "clarificationQuestions", u.clarificationQuestions(), "unsafe", u.unsafe(), "llm", llmCall(call));
        if (u.unsafe()) {
            Map<String, Object> update = new HashMap<>(refuse(trace, "MODEL_FLAGGED_UNSAFE",
                    u.unsafeReason() == null ? "The request was judged unsafe." : u.unsafeReason(), "model"));
            update.put(UNDERSTANDING, u);
            return update;
        }
        if (u.ambiguous()) {
            String route = clarifyOrLimit(state);
            detail.put("next", route.equals(CLARIFY) ? "request_clarification" : "decide");
            trace.end(TraceStatus.PASSED, "Question is ambiguous before retrieval; "
                    + (route.equals(CLARIFY) ? "asking the user" : "clarification limit reached"), detail);
            Map<String, Object> update = new HashMap<>();
            update.put(UNDERSTANDING, u);
            update.put(ROUTE, route);
            update.put(PENDING_CLARIFICATION, new PendingClarification(oneQuestion(u.clarificationQuestions()),
                    "query understanding (before retrieval)"));
            return update;
        }
        detail.put("next", "retrieve");
        trace.end(TraceStatus.PASSED, u.requiredInformation().size() + " required information item(s) identified", detail);
        return Map.of(UNDERSTANDING, u, ROUTE, CONTINUE);
    }

    // ⑤ ------------------------------------------------------------------------------------------

    Map<String, Object> retrieve(InvestigationState state, RunnableConfig config) {
        RunContext run = RunContext.of(config);
        InvestigationTrace trace = run.trace();
        trace.begin(Stage.RETRIEVAL);
        String text = state.investigatedText();
        RetrievalResult retrieved;
        try {
            // The caller's scope comes from this run, never from the checkpoint.
            retrieved = retriever.retrieve(text, run.caller(), topK);
        } catch (RuntimeException e) {
            throw new RetrievalUnavailableException("Retrieval failed", e);
        }
        Map<String, Object> detail = details("query", retrieved.query(), "topK", retrieved.topK(),
                "accessibleChunks", retrieved.accessibleChunks(), "vectorCandidates", retrieved.vectorCandidates(),
                "keywordCandidates", retrieved.keywordCandidates(), "latencyMs", retrieved.latencyMillis(),
                "chunks", retrieved.chunks().stream().map(c -> details("rank", c.rank(), "chunkId", c.chunkId(),
                        "documentId", c.documentId(), "fusedScore", c.fusedScore(), "vectorRank", c.vectorRank(),
                        "vectorScore", c.vectorScore(), "keywordRank", c.keywordRank(),
                        "keywordScore", c.keywordScore())).toList());
        if (retrieved.isEmpty()) {
            detail.put("next", "decide");
            trace.end(TraceStatus.PASSED, "No relevant passage found", detail);
            return Map.of(ROUTE, DECIDE, DECISION, insufficient(state, "No relevant passage was found"));
        }
        detail.put("next", "screen_content");
        trace.end(TraceStatus.PASSED, retrieved.chunks().size() + " passage(s) retrieved", detail);
        // Passages are held unscreened only until the next node screens them.
        return Map.of(ROUTE, CONTINUE, PASSAGES, retrieved.chunks().stream()
                .map(c -> new ScreenedPassage(c, c.text(), List.of())).toList());
    }

    // ⑥ ------------------------------------------------------------------------------------------

    Map<String, Object> screenContent(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.CONTENT_SCREENING);
        ContentSafetyScreen.Screened screened = contentSafety.screen(
                state.passages().stream().map(ScreenedPassage::chunk).toList());
        Map<String, Object> detail = details("kept", screened.kept().stream().map(ScreenedPassage::chunkId).toList(),
                "excluded", screened.excluded());
        if (screened.kept().isEmpty()) {
            detail.put("next", "decide");
            trace.end(TraceStatus.PASSED, "Every retrieved passage was excluded", detail);
            return Map.of(ROUTE, DECIDE, PASSAGES, List.of(), EXCLUSIONS, screened.excluded(),
                    DECISION, insufficient(state, "Every retrieved passage was excluded by content screening"));
        }
        detail.put("next", "extract_evidence");
        trace.end(TraceStatus.PASSED, screened.excluded().isEmpty() ? "No instruction-like content found"
                : screened.excluded().size() + " instruction-like paragraph(s) excluded", detail);
        return Map.of(ROUTE, CONTINUE, PASSAGES, screened.kept(), EXCLUSIONS, screened.excluded());
    }

    // ⑦ ------------------------------------------------------------------------------------------

    Map<String, Object> extractEvidence(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.EVIDENCE_EXTRACTION);
        LlmCallResult<Extraction.Result> call = llm.extract(new Extraction.Request(state.investigatedText(),
                state.requiredInformation(), state.passages().stream().map(p -> new Extraction.Passage(p.chunkId(),
                        p.chunk().documentId(), p.chunk().documentTitle(), p.text())).toList()));
        trace.end(TraceStatus.PASSED, call.value().facts().size() + " fact(s) proposed",
                details("facts", call.value().facts(), "llm", llmCall(call)));
        return Map.of(FACTS, call.value().facts());
    }

    Map<String, Object> groundEvidence(InvestigationState state, RunnableConfig config) {
        RunContext run = RunContext.of(config);
        InvestigationTrace trace = run.trace();
        trace.begin(Stage.EVIDENCE_GROUNDING);
        Set<String> excludedIds = state.exclusions().stream().filter(ContentSafetyScreen.Exclusion::wholePassage)
                .map(ContentSafetyScreen.Exclusion::chunkId).collect(Collectors.toSet());
        EvidenceGrounding.Result grounded = grounding.ground(state.facts(), state.requiredInformation(),
                state.passages(), excludedIds, run.caller());
        trace.end(TraceStatus.PASSED,
                grounded.accepted().size() + " fact(s) verified, " + grounded.rejected().size() + " rejected",
                details("accepted", grounded.accepted().stream().map(InvestigationNodes::describe).toList(),
                        "rejected", grounded.rejected().stream().map(r -> details("reason", r.reason(),
                                "detail", r.detail(), "requiredItemId", r.fact().requiredItemId(),
                                "chunkId", r.fact().chunkId(), "quote", r.fact().quote(),
                                "value", r.fact().value())).toList()));
        return Map.of(EVIDENCE, grounded.accepted());
    }

    // ⑧ ------------------------------------------------------------------------------------------

    Map<String, Object> compareEvidence(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        List<GroundedEvidence> evidence = state.evidence();
        List<RequiredInformation> required = state.requiredInformation();

        trace.begin(Stage.EVIDENCE_COMPARISON);
        Comparison.Result comparison = null;
        if (evidence.isEmpty()) {
            trace.end(TraceStatus.PASSED, "No verified evidence; comparison skipped", details());
        } else {
            LlmCallResult<Comparison.Result> call = llm.compare(new Comparison.Request(state.investigatedText(),
                    state.understanding().map(Understanding.Result::constraints).orElse(List.of()), state.asOf(),
                    required, evidence.stream().map(GroundedEvidence::toComparisonEvidence).toList()));
            comparison = call.value();
            trace.end(TraceStatus.PASSED, comparison.items().size() + " item assessment(s) returned",
                    details("assessments", comparison.items(), "asOf", state.asOf(), "llm", llmCall(call)));
        }

        trace.begin(Stage.COMPARISON_VERIFICATION);
        List<ItemState> states = comparisonVerifier.verify(required, evidence, comparison, state.asOf());
        long adjusted = states.stream().filter(s -> !s.adjustments().isEmpty()).count();
        trace.end(TraceStatus.PASSED, adjusted == 0 ? "Assessments verified without changes"
                : adjusted + " item assessment(s) corrected", details("items", states));
        return Map.of(ITEM_STATES, states);
    }

    // ⑨ ------------------------------------------------------------------------------------------

    Map<String, Object> assessSufficiency(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.SUFFICIENCY);
        SufficiencyAssessor.Decision decision = sufficiency.assess(state.itemStates().orElse(List.of()), state.evidence());
        Map<String, Object> detail = details("outcome", decision.outcome(), "reasons", decision.reasons(),
                "gaps", decision.gaps(), "clarificationQuestions", decision.clarificationQuestions());
        Map<String, Object> update = new HashMap<>();
        update.put(DECISION, decision);
        String route;
        if (decision.sufficient()) {
            route = CONTINUE;
            detail.put("next", "compose_answer");
        } else if (decision.outcome() == InvestigationOutcome.CLARIFICATION_REQUIRED) {
            // Post-retrieval ambiguity: the evidence depends on a condition the user did not state.
            route = clarifyOrLimit(state);
            detail.put("next", route.equals(CLARIFY) ? "request_clarification" : "decide");
            update.put(PENDING_CLARIFICATION, new PendingClarification(
                    oneQuestion(decision.clarificationQuestions()), "evidence sufficiency (after retrieval)"));
        } else {
            route = DECIDE;
            detail.put("next", "decide");
        }
        update.put(ROUTE, route);
        trace.end(TraceStatus.PASSED, String.join("; ", decision.reasons()), detail);
        return update;
    }

    // ⑩ ------------------------------------------------------------------------------------------

    Map<String, Object> composeAnswer(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.ANSWER_COMPOSITION);
        List<ItemState> states = state.itemStates().orElse(List.of());
        Set<String> relevant = states.stream().flatMap(s -> Stream.concat(s.supportingEvidenceIds().stream(),
                s.conflicts().stream().flatMap(c -> c.evidenceIds().stream()))).collect(Collectors.toSet());
        LlmCallResult<Composition.Result> call = llm.compose(new Composition.Request(state.investigatedText(),
                state.requiredInformation(),
                states.stream().map(s -> new Comparison.ItemAssessment(s.requiredItemId(), s.status(),
                        s.supportingEvidenceIds(), s.conflicts(), s.condition())).toList(),
                state.evidence().stream().filter(e -> relevant.contains(e.evidenceId()))
                        .map(GroundedEvidence::toComparisonEvidence).toList()));
        Composition.Result answer = call.value();
        trace.end(TraceStatus.PASSED, answer.claims().size() + " claim(s) composed",
                details("claims", answer.claims(), "conflictNotes", answer.conflictNotes(), "gaps", answer.gaps(),
                        "nextAction", answer.nextAction(), "llm", llmCall(call), "next", "validate_claims"));
        return Map.of(COMPOSITION, answer);
    }

    // ⑪a -----------------------------------------------------------------------------------------

    Map<String, Object> validateClaims(InvestigationState state, RunnableConfig config) {
        RunContext run = RunContext.of(config);
        InvestigationTrace trace = run.trace();
        trace.begin(Stage.CLAIM_VALIDATION);
        List<Composition.Claim> claims = state.composition()
                .orElseThrow(() -> new IllegalStateException("No composed answer to validate")).claims();
        ClaimValidator.Result result = claimValidator.validate(claims, state.itemStates().orElse(List.of()),
                state.evidence(), state.passages(), wholeExclusions(state), run.caller());
        trace.end(TraceStatus.PASSED, result.valid().size() + " of " + claims.size() + " claim(s) passed, "
                        + result.rejected().size() + " removed, " + result.dropped().size() + " citation(s) dropped",
                details("valid", result.valid().stream().map(c -> details("claimId", c.claimId(),
                                "requiredItemId", c.requiredItemId(), "citations", c.citations().stream()
                                        .map(InvestigationNodes::reference).toList())).toList(),
                        "rejected", result.rejected().stream().map(r -> details("claimId", r.claimId(),
                                "requiredItemId", r.requiredItemId(), "reason", r.reason(), "detail", r.detail(),
                                "text", r.text())).toList(),
                        "droppedCitations", result.dropped(),
                        "next", "validate_semantics"));
        return Map.of(CLAIM_CHECK, result);
    }

    // ⑪b -----------------------------------------------------------------------------------------

    Map<String, Object> validateSemantics(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.SEMANTIC_VALIDATION);
        List<ValidatedClaim> claims = state.claimCheck()
                .orElseThrow(() -> new IllegalStateException("Claims were not validated")).valid();
        if (claims.isEmpty()) {
            trace.end(TraceStatus.PASSED, "No claim left to validate; skipped", details("next", "decide"));
            return Map.of(VERDICTS, List.of());
        }
        Map<String, ScreenedPassage> passages = state.passages().stream()
                .collect(Collectors.toMap(ScreenedPassage::chunkId, Function.identity(), (a, b) -> a));
        // The validator sees only each claim and its validated cited passages: no earlier reasoning.
        LlmCallResult<ClaimValidation.Result> call = llm.validateClaims(new ClaimValidation.Request(claims.stream()
                .map(c -> new ClaimValidation.ClaimToValidate(c.claimId(), c.text(), c.citations().stream()
                        .map(ValidCitation::chunkId).distinct()
                        .map(id -> new ClaimValidation.CitedPassage(id, passages.get(id).text())).toList()))
                .toList()));
        List<FinalVerdict> verdicts = verdictVerifier.verify(claims, call.value(), passages);
        long supported = verdicts.stream().filter(FinalVerdict::supported).count();
        long downgraded = verdicts.stream().filter(v -> v.adjustment() != null).count();
        trace.end(TraceStatus.PASSED, supported + " of " + verdicts.size() + " claim(s) supported"
                        + (downgraded == 0 ? "" : ", " + downgraded + " verdict(s) downgraded"),
                details("verdicts", verdicts.stream().map(v -> details("claimId", v.claimId(),
                                "requiredItemId", v.requiredItemId(), "modelVerdict", v.modelVerdict(),
                                "verdict", v.verdict(), "reasonCode", v.reasonCode(), "reason", v.reason(),
                                "evidenceSpan", v.evidenceSpan(), "adjustment", v.adjustment())).toList(),
                        "ignoredVerdicts", call.value().verdicts().stream().map(ClaimValidation.Verdict::claimId)
                                .filter(id -> claims.stream().noneMatch(c -> c.claimId().equals(id))).toList(),
                        "llm", llmCall(call), "next", "decide"));
        return Map.of(VERDICTS, verdicts);
    }

    // Human in the loop ---------------------------------------------------------------------------

    /** Prepares the pause; the graph is interrupted after this node until the user replies. */
    Map<String, Object> requestClarification(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.CLARIFICATION_REQUESTED);
        PendingClarification pending = state.pendingClarification()
                .orElseThrow(() -> new IllegalStateException("No clarification question prepared"));
        InvestigationReport report = assembler(state).paused(pending.question());
        trace.end(TraceStatus.STOPPED, "Paused for clarification " + (state.clarifications().size() + 1)
                        + " of " + maxRounds,
                details("question", pending.question(), "raisedBy", pending.raisedBy(),
                        "clarificationsSoFar", state.clarifications().size(), "maxRounds", maxRounds,
                        "next", "apply_clarification (after the user replies)"));
        return Map.of(REPORT, report);
    }

    /** Runs on resume: the clarification is already appended; start a fresh round from safety screening. */
    Map<String, Object> applyClarification(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.CLARIFICATION_APPLIED);
        Map<String, Object> reset = new LinkedHashMap<>();
        PER_ROUND.forEach(key -> reset.put(key, AgentState.MARK_FOR_REMOVAL));
        trace.end(TraceStatus.PASSED, "Starting round " + (state.clarifications().size() + 1)
                        + " with the question and " + state.clarifications().size() + " clarification(s)",
                details("investigatedText", state.investigatedText(), "reset", PER_ROUND, "next", "safety_screen"));
        return reset;
    }

    // ⑫ ------------------------------------------------------------------------------------------

    Map<String, Object> decide(InvestigationState state, RunnableConfig config) {
        InvestigationTrace trace = RunContext.of(config).trace();
        trace.begin(Stage.DECISION);
        ReportAssembler assembler = assembler(state, state.itemStates().orElse(null));
        SufficiencyAssessor.Decision decision = state.decision().orElse(null);
        InvestigationReport report;
        String reason;
        List<String> lostSupport = List.of();
        if (CLARIFICATION_LIMIT.equals(state.route().orElse(null))) {
            String open = state.pendingClarification().map(PendingClarification::question).orElse("");
            report = assembler.clarificationLimitReached(open.isBlank() ? List.of() : List.of(open));
            reason = "Still ambiguous after " + state.clarifications().size() + " clarification(s); not resumable";
        } else if (decision != null && decision.outcome() == InvestigationOutcome.INSUFFICIENT_EVIDENCE) {
            report = assembler.insufficient(decision.gaps());
            reason = String.join("; ", decision.reasons());
        } else if (decision != null && decision.sufficient() && state.verdicts().isPresent()) {
            ClaimValidator.Result checked = state.claimCheck().orElseThrow();
            List<FinalVerdict> verdicts = state.verdicts().get();
            FinalDecision.Result fin = finalDecision.decide(state.itemStates().orElse(List.of()), state.evidence(),
                    checked.valid(), verdicts);
            assembler = assembler(state, fin.items()).rejected(rejectedClaims(checked, verdicts));
            lostSupport = fin.itemsLostSupport();
            if (fin.decision().sufficient()) {
                report = assembler.completed(fin.survivingClaims().stream().map(c -> new AnswerClaim(c.claimId(),
                        c.requiredItemId(), c.text(), c.citations().stream().map(ValidCitation::source).toList()))
                        .toList());
                reason = "Every required item is supported by validated claims; "
                        + fin.survivingClaims().size() + " claim(s)";
            } else {
                report = assembler.insufficient(fin.decision().gaps());
                reason = "After final validation: " + String.join("; ", fin.decision().reasons());
            }
        } else {
            throw new IllegalStateException("No basis for a decision (route " + state.route().orElse("none") + ")");
        }
        trace.end(TraceStatus.STOPPED, report.outcome() + ": " + reason,
                details("outcome", report.outcome(), "resumable", report.resumable(), "reason", reason,
                        "claims", report.answer().size(), "itemsLostSupport", lostSupport,
                        "rejectedClaims", report.rejectedClaims().size(), "gaps", report.gaps(),
                        "evidence", report.answer().stream().flatMap(c -> c.citations().stream())
                                .map(c -> c.chunkId() + " [" + c.startOffset() + "," + c.endOffset() + ")").toList()));
        return Map.of(REPORT, report);
    }

    // helpers -------------------------------------------------------------------------------------

    private Map<String, Object> refuse(InvestigationTrace trace, String reasonCode, String reason, String detectedBy) {
        trace.end(TraceStatus.REFUSED, reason, details("reasonCode", reasonCode, "detectedBy", detectedBy, "next", "end"));
        return Map.of(ROUTE, REFUSED, REFUSAL, new Refusal(reasonCode, reason, detectedBy));
    }

    /** Asks the user, unless the maximum number of clarifications has already been given. */
    private String clarifyOrLimit(InvestigationState state) {
        return state.clarifications().size() < maxRounds ? CLARIFY : CLARIFICATION_LIMIT;
    }

    /** One focused question per round; several open points are asked together. */
    private static String oneQuestion(List<String> questions) {
        return questions.size() == 1 ? questions.get(0) : String.join(" ", questions);
    }

    private static SufficiencyAssessor.Decision insufficient(InvestigationState state, String reason) {
        return new SufficiencyAssessor.Decision(InvestigationOutcome.INSUFFICIENT_EVIDENCE, List.of(reason),
                state.requiredInformation().stream().map(RequiredInformation::description).toList(), List.of());
    }

    private ReportAssembler assembler(InvestigationState state) {
        return assembler(state, state.itemStates().orElse(null));
    }

    private ReportAssembler assembler(InvestigationState state, List<ItemState> items) {
        ReportAssembler assembler = new ReportAssembler(state.investigationId(), state.question(),
                state.clarifications(), state.asOf(), maxRounds).excluded(state.exclusions());
        if (items == null) {
            assembler.unassessed(state.requiredInformation());
        } else {
            assembler.assessed(items, state.evidence());
        }
        return assembler;
    }

    /** Claims removed by ⑪a or ⑪b, for the report; contradicted ones name the contradicting source. */
    private static List<RejectedClaim> rejectedClaims(ClaimValidator.Result checked, List<FinalVerdict> verdicts) {
        List<RejectedClaim> rejected = new java.util.ArrayList<>();
        checked.rejected().forEach(r -> rejected.add(new RejectedClaim(r.claimId(), r.requiredItemId(),
                "CLAIM_VALIDATION", r.reason().name(), r.detail(), null)));
        verdicts.stream().filter(v -> !v.supported()).forEach(v -> rejected.add(new RejectedClaim(v.claimId(),
                v.requiredItemId(), "SEMANTIC_VALIDATION", v.verdict().name(),
                v.adjustment() != null ? v.adjustment() : v.reason(),
                v.source() == null ? null : v.source().source())));
        return List.copyOf(rejected);
    }

    private static Set<String> wholeExclusions(InvestigationState state) {
        return state.exclusions().stream().filter(ContentSafetyScreen.Exclusion::wholePassage)
                .map(ContentSafetyScreen.Exclusion::chunkId).collect(Collectors.toSet());
    }

    private static Map<String, Object> reference(ValidCitation c) {
        return details("chunkId", c.chunkId(), "documentId", c.source().documentId(),
                "startOffset", c.source().startOffset(), "endOffset", c.source().endOffset());
    }

    private static Map<String, Object> describe(GroundedEvidence e) {
        return details("evidenceId", e.evidenceId(), "requiredItemId", e.requiredItemId(), "chunkId", e.chunkId(),
                "documentId", e.documentId(), "section", e.section(), "quote", e.quote(),
                "quoteStart", e.quoteStart(), "quoteEnd", e.quoteEnd(), "value", e.value(), "claim", e.claim());
    }

    private static Map<String, Object> llmCall(LlmCallResult<?> call) {
        return details("provider", call.provider(), "attempts", call.attempts(), "durationMs", call.durationMs());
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
