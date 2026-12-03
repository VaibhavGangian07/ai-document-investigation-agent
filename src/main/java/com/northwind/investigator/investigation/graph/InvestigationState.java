package com.northwind.investigator.investigation.graph;

import com.northwind.investigator.investigation.InvestigationReport;
import com.northwind.investigator.investigation.stage.ClaimValidator;
import com.northwind.investigator.investigation.stage.ContentSafetyScreen;
import com.northwind.investigator.investigation.stage.GroundedEvidence;
import com.northwind.investigator.investigation.stage.ItemState;
import com.northwind.investigator.investigation.stage.ScreenedPassage;
import com.northwind.investigator.investigation.stage.SufficiencyAssessor;
import com.northwind.investigator.investigation.stage.VerdictVerifier;
import com.northwind.investigator.llm.contract.Composition;
import com.northwind.investigator.llm.contract.Extraction;
import com.northwind.investigator.llm.contract.Understanding;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.type.TypeFactory;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The shared state of an investigation graph, checkpointed after every node.
 * <p>
 * Carried across clarification rounds: the question, the clarifications (appended verbatim) and
 * the as-of date. Everything else is derived within a round and reset when a clarification is
 * applied. The caller's access scope is deliberately not part of the state: it is supplied by
 * every run (see {@link RunContext}), so a resumed run is authorized for the caller who resumed it.
 */
public class InvestigationState extends AgentState {

    public static final String INVESTIGATION_ID = "investigationId";
    public static final String QUESTION = "question";
    public static final String AS_OF = "asOf";
    public static final String CLARIFICATIONS = "clarifications";
    public static final String ROUTE = "route";
    public static final String UNDERSTANDING = "understanding";
    public static final String PASSAGES = "passages";
    public static final String EXCLUSIONS = "exclusions";
    public static final String FACTS = "facts";
    public static final String EVIDENCE = "evidence";
    public static final String ITEM_STATES = "itemStates";
    public static final String DECISION = "decision";
    public static final String COMPOSITION = "composition";
    public static final String CLAIM_CHECK = "claimCheck";
    public static final String VERDICTS = "verdicts";
    public static final String PENDING_CLARIFICATION = "pendingClarification";
    public static final String REFUSAL = "refusal";
    public static final String REPORT = "report";

    /** Keys derived within one round; removed when a clarification starts a new round. */
    public static final List<String> PER_ROUND = List.of(ROUTE, UNDERSTANDING, PASSAGES, EXCLUSIONS, FACTS, EVIDENCE,
            ITEM_STATES, DECISION, COMPOSITION, CLAIM_CHECK, VERDICTS, PENDING_CLARIFICATION, REPORT);

    /** A clarification the investigation is waiting for. */
    public record PendingClarification(String question, String raisedBy) {
    }

    /** Why the request was refused as unsafe. */
    public record Refusal(String reasonCode, String reason, String detectedBy) {
    }

    public InvestigationState(Map<String, Object> data) {
        super(data);
    }

    /** Clarifications are appended, never replaced. */
    public static Map<String, Channel<?>> channels() {
        return Map.of(CLARIFICATIONS, Channels.appender(ArrayList::new));
    }

    /** The Java type of every state key, for checkpoint (de)serialization. */
    public static Map<String, JavaType> types(TypeFactory t) {
        Map<String, JavaType> types = new LinkedHashMap<>();
        types.put(INVESTIGATION_ID, t.constructType(String.class));
        types.put(QUESTION, t.constructType(String.class));
        types.put(AS_OF, t.constructType(LocalDate.class));
        types.put(CLARIFICATIONS, t.constructCollectionType(List.class, String.class));
        types.put(ROUTE, t.constructType(String.class));
        types.put(UNDERSTANDING, t.constructType(Understanding.Result.class));
        types.put(PASSAGES, t.constructCollectionType(List.class, ScreenedPassage.class));
        types.put(EXCLUSIONS, t.constructCollectionType(List.class, ContentSafetyScreen.Exclusion.class));
        types.put(FACTS, t.constructCollectionType(List.class, Extraction.ExtractedFact.class));
        types.put(EVIDENCE, t.constructCollectionType(List.class, GroundedEvidence.class));
        types.put(ITEM_STATES, t.constructCollectionType(List.class, ItemState.class));
        types.put(DECISION, t.constructType(SufficiencyAssessor.Decision.class));
        types.put(COMPOSITION, t.constructType(Composition.Result.class));
        types.put(CLAIM_CHECK, t.constructType(ClaimValidator.Result.class));
        types.put(VERDICTS, t.constructCollectionType(List.class, VerdictVerifier.FinalVerdict.class));
        types.put(PENDING_CLARIFICATION, t.constructType(PendingClarification.class));
        types.put(REFUSAL, t.constructType(Refusal.class));
        types.put(REPORT, t.constructType(InvestigationReport.class));
        return types;
    }

    public String investigationId() { return this.<String>value(INVESTIGATION_ID).orElseThrow(); }
    public String question() { return this.<String>value(QUESTION).orElseThrow(); }
    public LocalDate asOf() { return this.<LocalDate>value(AS_OF).orElseThrow(); }
    public List<String> clarifications() { return this.<List<String>>value(CLARIFICATIONS).orElse(List.of()); }
    public Optional<String> route() { return value(ROUTE); }
    public Optional<Understanding.Result> understanding() { return value(UNDERSTANDING); }
    public List<ScreenedPassage> passages() { return this.<List<ScreenedPassage>>value(PASSAGES).orElse(List.of()); }
    public List<ContentSafetyScreen.Exclusion> exclusions() {
        return this.<List<ContentSafetyScreen.Exclusion>>value(EXCLUSIONS).orElse(List.of());
    }
    public List<Extraction.ExtractedFact> facts() { return this.<List<Extraction.ExtractedFact>>value(FACTS).orElse(List.of()); }
    public List<GroundedEvidence> evidence() { return this.<List<GroundedEvidence>>value(EVIDENCE).orElse(List.of()); }
    public Optional<List<ItemState>> itemStates() { return value(ITEM_STATES); }
    public Optional<SufficiencyAssessor.Decision> decision() { return value(DECISION); }
    public Optional<Composition.Result> composition() { return value(COMPOSITION); }
    public Optional<ClaimValidator.Result> claimCheck() { return value(CLAIM_CHECK); }
    public Optional<List<VerdictVerifier.FinalVerdict>> verdicts() { return value(VERDICTS); }
    public Optional<PendingClarification> pendingClarification() { return value(PENDING_CLARIFICATION); }
    public Optional<Refusal> refusal() { return value(REFUSAL); }
    public Optional<InvestigationReport> report() { return value(REPORT); }

    /** The text investigated in this round: the question plus every clarification, verbatim. */
    public String investigatedText() {
        List<String> parts = new ArrayList<>();
        parts.add(question());
        parts.addAll(clarifications());
        return String.join(" ", parts);
    }

    public List<Understanding.RequiredInformation> requiredInformation() {
        return understanding().map(Understanding.Result::requiredInformation).orElse(List.of());
    }
}
